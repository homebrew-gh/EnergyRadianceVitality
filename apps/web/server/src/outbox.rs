//! Background relay-publish outbox.
//!
//! Handlers sign events synchronously (cheap, local) and hand the signed event
//! to the outbox, which performs the slow relay round-trip in a detached task
//! with retry + backoff. This lets the HTTP request return immediately so the
//! UI can update optimistically while delivery happens in the background.
//!
//! Note: NIP-42 AUTH means sending needs the user's keys, so a queued send can
//! only run while the keys are in memory. The outbox therefore keeps an
//! in-memory cloned `Keys` for the lifetime of each pending/failed item (the
//! same trust model as the unlocked session). Pending sends do not survive a
//! server restart; the client reconciles by re-fetching from the relay.

use std::sync::Arc;
use std::time::Duration;

use nostr::{Event, Keys};
use serde::Serialize;
use tokio::sync::{Mutex, Semaphore};

use crate::config::Config;
use crate::nostr_support::send_event_to_relays;

/// Max relay-send attempts before an item is parked in `failed`.
const MAX_ATTEMPTS: u32 = 5;
/// Backoff schedule (seconds) between attempts.
const BACKOFF_SECS: [u64; 4] = [1, 3, 8, 20];
/// Pause before the next send of any item. Each send is its own relay connection, and relays
/// count connections and events per minute; a save of several workouts is a burst of both.
const SEND_GAP: Duration = Duration::from_millis(1500);
/// Queue-wide pause after the relay says it is rate limiting, by how many times in a row.
const RATE_LIMIT_PAUSE_SECS: [u64; 5] = [30, 60, 120, 300, 600];
/// Rate-limited tries an item may spend before it is parked in `failed`.
const MAX_RATE_LIMITED: u32 = 8;

/// Whether a relay error means "slow down" rather than "this event is bad".
fn is_rate_limited(error: &str) -> bool {
    let e = error.to_ascii_lowercase();
    e.contains("rate-limited")
        || e.contains("rate limit")
        || e.contains("too many")
        || e.contains("slow down")
}

#[derive(Clone)]
pub struct Outbox {
    inner: Arc<Mutex<Inner>>,
    /// One relay send at a time. A burst of parallel sends (a workout library save is
    /// index + one event per workout) trips relay rate limits and gets events rejected.
    send_slot: Arc<Semaphore>,
    /// Shared rate-limit pause: every queued send waits until it has passed.
    pause: Arc<Mutex<Pause>>,
}

#[derive(Default)]
struct Pause {
    until: Option<tokio::time::Instant>,
    streak: usize,
}

struct Inner {
    seq: u64,
    pending: usize,
    failed: Vec<FailedItem>,
}

/// A send that exhausted its retries and is awaiting a manual retry.
struct FailedItem {
    id: u64,
    label: String,
    keys: Keys,
    event: Event,
    relay_urls: Vec<String>,
    cfg: Config,
    last_error: String,
}

#[derive(Serialize, Clone)]
pub struct OutboxStatus {
    pub pending: usize,
    pub failed: usize,
    pub failed_items: Vec<OutboxFailedView>,
}

#[derive(Serialize, Clone)]
pub struct OutboxFailedView {
    pub id: u64,
    pub label: String,
    pub error: String,
}

impl Outbox {
    pub fn new() -> Self {
        Self {
            inner: Arc::new(Mutex::new(Inner {
                seq: 0,
                pending: 0,
                failed: Vec::new(),
            })),
            send_slot: Arc::new(Semaphore::new(1)),
            pause: Arc::new(Mutex::new(Pause::default())),
        }
    }

    /// Queue a signed event for background delivery. Returns immediately; the
    /// relay round-trip happens in a detached task.
    pub async fn enqueue(
        &self,
        cfg: Config,
        keys: Keys,
        event: Event,
        relay_urls: Vec<String>,
        label: String,
    ) {
        let id = {
            let mut inner = self.inner.lock().await;
            inner.seq += 1;
            inner.pending += 1;
            inner.seq
        };
        self.spawn_send(id, cfg, keys, event, relay_urls, label);
    }

    fn spawn_send(
        &self,
        id: u64,
        cfg: Config,
        keys: Keys,
        event: Event,
        relay_urls: Vec<String>,
        label: String,
    ) {
        let outbox = self.clone();
        tokio::spawn(async move {
            let mut last_error = String::new();
            let mut attempt: u32 = 0;
            let mut rate_limited: u32 = 0;
            while attempt < MAX_ATTEMPTS && rate_limited < MAX_RATE_LIMITED {
                let cfg_for_opts = cfg.clone();
                let result = {
                    let _slot = outbox
                        .send_slot
                        .acquire()
                        .await
                        .expect("outbox send semaphore is never closed");
                    let until = outbox.pause.lock().await.until;
                    if let Some(until) = until {
                        tokio::time::sleep_until(until).await;
                    }
                    let result = send_event_to_relays(&keys, &relay_urls, &event, |url| {
                        cfg_for_opts.relay_connect_options(url)
                    })
                    .await;
                    tokio::time::sleep(SEND_GAP).await;
                    result
                };
                match result {
                    Ok(()) => {
                        {
                            let mut pause = outbox.pause.lock().await;
                            pause.until = None;
                            pause.streak = 0;
                        }
                        let mut inner = outbox.inner.lock().await;
                        inner.pending = inner.pending.saturating_sub(1);
                        tracing::debug!(%id, %label, "outbox delivered event");
                        return;
                    }
                    Err(err) => {
                        last_error = err.to_string();
                        if is_rate_limited(&last_error) {
                            rate_limited += 1;
                            let mut pause = outbox.pause.lock().await;
                            let secs = RATE_LIMIT_PAUSE_SECS
                                [pause.streak.min(RATE_LIMIT_PAUSE_SECS.len() - 1)];
                            let until = tokio::time::Instant::now() + Duration::from_secs(secs);
                            // Items failing together extend one pause rather than stacking.
                            if pause.until.map_or(true, |current| current < until) {
                                pause.until = Some(until);
                                pause.streak += 1;
                            }
                            tracing::warn!(%id, %label, pause_secs = secs, error = %last_error, "relay rate limited; pausing outbox");
                            continue;
                        }
                        tracing::warn!(%id, %label, attempt, error = %last_error, "outbox send failed");
                        if let Some(backoff) = BACKOFF_SECS.get(attempt as usize) {
                            tokio::time::sleep(Duration::from_secs(*backoff)).await;
                        }
                        attempt += 1;
                    }
                }
            }
            let mut inner = outbox.inner.lock().await;
            inner.pending = inner.pending.saturating_sub(1);
            inner.failed.push(FailedItem {
                id,
                label,
                keys,
                event,
                relay_urls,
                cfg,
                last_error,
            });
        });
    }

    pub async fn status(&self) -> OutboxStatus {
        let inner = self.inner.lock().await;
        OutboxStatus {
            pending: inner.pending,
            failed: inner.failed.len(),
            failed_items: inner
                .failed
                .iter()
                .map(|f| OutboxFailedView {
                    id: f.id,
                    label: f.label.clone(),
                    error: f.last_error.clone(),
                })
                .collect(),
        }
    }

    /// Discard all currently-failed items without retrying. Used when the user
    /// dismisses a stuck "not synced" badge (e.g. the relay keeps rejecting an
    /// event). Returns the number of items cleared.
    pub async fn clear_failed(&self) -> usize {
        let mut inner = self.inner.lock().await;
        let count = inner.failed.len();
        inner.failed.clear();
        count
    }

    /// Re-queue all currently-failed items for another round of delivery.
    pub async fn retry_failed(&self) -> usize {
        let items: Vec<FailedItem> = {
            let mut inner = self.inner.lock().await;
            std::mem::take(&mut inner.failed)
        };
        let count = items.len();
        for item in items {
            let id = {
                let mut inner = self.inner.lock().await;
                inner.pending += 1;
                item.id
            };
            self.spawn_send(
                id,
                item.cfg,
                item.keys,
                item.event,
                item.relay_urls,
                item.label,
            );
        }
        count
    }
}

impl Default for Outbox {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(test)]
mod tests {
    use super::is_rate_limited;

    #[test]
    fn recognises_rate_limit_replies() {
        assert!(is_rate_limited("relay rejected event: rate-limited: slow down"));
        assert!(is_rate_limited("wss://r: relay rejected event: Too many requests"));
        assert!(!is_rate_limited("relay rejected event: invalid: bad signature"));
    }
}
