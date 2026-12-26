//! The Blossom files listed in `erv/media/library`: fetched, checked against
//! the hash of the encrypted file, decrypted, and checked against the hash of
//! the plain file.

use std::collections::{BTreeMap, HashSet};
use std::future::Future;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use aes_gcm::aead::{Aead, KeyInit};
use aes_gcm::{Aes256Gcm, Key, Nonce};
use base64::Engine;
use serde::Serialize;
use serde_json::Value;
use sha2::{Digest, Sha256};

use crate::blossom::{blob_fetch_candidates, fetch_blossom_blob, BlobOrigin};

/// One attempt at one address, connection included.
const FETCH_TIMEOUT: Duration = Duration::from_secs(120);

#[derive(Debug, Clone, Serialize)]
pub struct MissingFile {
    /// Position in the media library's `items`.
    pub index: usize,
    pub id: Option<String>,
    pub source: Option<String>,
    pub date: Option<String>,
    pub sha256: Option<String>,
    pub reason: String,
}

#[derive(Debug, Default)]
pub struct MediaFiles {
    pub listed: usize,
    /// Plain files by lowercase sha256.
    pub files: BTreeMap<String, Vec<u8>>,
    /// Items in the export per `source` (`body_tracker`, `cardio_route`, …).
    pub by_source: BTreeMap<String, usize>,
    pub missing: Vec<MissingFile>,
}

/// Fetch, check and decrypt every item. `fetch` gets the stored URL and the
/// sha256 of the encrypted file.
pub async fn fetch_media<F, Fut>(library: Option<&Value>, fetch: F) -> MediaFiles
where
    F: Fn(String, String) -> Fut,
    Fut: Future<Output = Result<Vec<u8>, String>>,
{
    let mut out = MediaFiles::default();
    let Some(items) = library
        .and_then(|l| l.get("items"))
        .and_then(Value::as_array)
    else {
        return out;
    };
    out.listed = items.len();
    for (index, item) in items.iter().enumerate() {
        let text = |key: &str| item.get(key).and_then(Value::as_str).map(str::to_string);
        match fetch_item(item, &fetch).await {
            Ok((sha256, plain)) => {
                out.files.insert(sha256, plain);
                let source = text("source").unwrap_or_else(|| "unknown".into());
                *out.by_source.entry(source).or_default() += 1;
            }
            Err(reason) => out.missing.push(MissingFile {
                index,
                id: text("id"),
                source: text("source"),
                date: text("date"),
                sha256: text("sha256"),
                reason,
            }),
        }
    }
    out
}

fn hash_field(item: &Value, key: &str) -> Result<String, String> {
    item.get(key)
        .and_then(Value::as_str)
        .filter(|s| s.len() == 64 && s.bytes().all(|b| b.is_ascii_hexdigit()))
        .map(str::to_ascii_lowercase)
        .ok_or_else(|| format!("the library entry has no valid {key}"))
}

fn check_hash(what: &str, want: &str, bytes: &[u8]) -> Result<(), String> {
    let actual = hex::encode(Sha256::digest(bytes));
    if actual == want {
        Ok(())
    } else {
        Err(format!(
            "the {what} does not match its hash: it hashes to {actual}"
        ))
    }
}

/// The plain file and its sha256.
async fn fetch_item<F, Fut>(item: &Value, fetch: &F) -> Result<(String, Vec<u8>), String>
where
    F: Fn(String, String) -> Fut,
    Fut: Future<Output = Result<Vec<u8>, String>>,
{
    let sha256 = hash_field(item, "sha256")?;
    let encrypted_sha256 = hash_field(item, "encryptedSha256")?;
    let encryption = item.get("encryption").cloned().unwrap_or_default();
    let algorithm = encryption["algorithm"].as_str().unwrap_or("AES-256-GCM");
    if algorithm != "AES-256-GCM" {
        return Err(format!("unknown encryption {algorithm}"));
    }
    let decode = |key: &str, len: usize| {
        encryption[key]
            .as_str()
            .and_then(|s| base64::engine::general_purpose::STANDARD.decode(s).ok())
            .filter(|bytes| bytes.len() == len)
            .ok_or("the library entry has no valid file key")
    };
    let key = decode("keyBase64", 32)?;
    let nonce = decode("nonceBase64", 12)?;
    let url = item["blobUrl"].as_str().unwrap_or_default().to_string();

    let sealed = fetch(url, encrypted_sha256.clone()).await?;
    check_hash("encrypted file", &encrypted_sha256, &sealed)?;
    let plain = Aes256Gcm::new(Key::<Aes256Gcm>::from_slice(&key))
        .decrypt(Nonce::from_slice(&nonce), sealed.as_slice())
        .map_err(|_| "could not decrypt the file with its key")?;
    check_hash("decrypted file", &sha256, &plain)?;
    Ok((sha256, plain))
}

/// Fetches from the configured relays' Blossom addresses, then from where the
/// phone stored the file, and stops trying an address that cannot be reached.
#[derive(Clone)]
pub struct BlobFetcher {
    origins: Arc<Vec<BlobOrigin>>,
    elsewhere_tls: Arc<dyn Fn(&str) -> bool + Send + Sync>,
    unreachable: Arc<Mutex<HashSet<String>>>,
}

impl BlobFetcher {
    pub fn new(
        origins: Vec<BlobOrigin>,
        elsewhere_tls: impl Fn(&str) -> bool + Send + Sync + 'static,
    ) -> Self {
        Self {
            origins: Arc::new(origins),
            elsewhere_tls: Arc::new(elsewhere_tls),
            unreachable: Arc::default(),
        }
    }

    pub async fn fetch(&self, url: String, encrypted_sha256: String) -> Result<Vec<u8>, String> {
        let candidates = blob_fetch_candidates(&url, &encrypted_sha256, &self.origins, |origin| {
            (self.elsewhere_tls)(origin)
        });
        let mut errors = Vec::new();
        for (candidate, origin) in candidates {
            if self.is_unreachable(&origin.origin) {
                errors.push(format!(
                    "{}: not tried again, it could not be reached",
                    origin.origin
                ));
                continue;
            }
            let accept_invalid_tls = origin.accept_invalid_tls;
            let attempt = tokio::task::spawn_blocking(move || {
                fetch_blossom_blob(&candidate, accept_invalid_tls)
            });
            let error = match tokio::time::timeout(FETCH_TIMEOUT, attempt).await {
                // A wrong or cut-off answer must not hide a good copy elsewhere.
                Ok(Ok(Ok((bytes, _)))) => {
                    match check_hash("encrypted file", &encrypted_sha256, &bytes) {
                        Ok(()) => return Ok(bytes),
                        Err(e) => e,
                    }
                }
                Ok(Ok(Err(e))) => {
                    if e.contains("unreachable") || e.starts_with("TLS") {
                        self.mark_unreachable(&origin.origin);
                    }
                    e
                }
                Ok(Err(_)) => "the download stopped unexpectedly".into(),
                Err(_) => {
                    self.mark_unreachable(&origin.origin);
                    "unreachable: no answer in time".into()
                }
            };
            errors.push(format!("{}: {error}", origin.origin));
        }
        if errors.is_empty() {
            return Err("there is no address to fetch the file from".into());
        }
        Err(errors.join("; "))
    }

    fn is_unreachable(&self, origin: &str) -> bool {
        self.unreachable
            .lock()
            .is_ok_and(|set| set.contains(origin))
    }

    fn mark_unreachable(&self, origin: &str) {
        if let Ok(mut set) = self.unreachable.lock() {
            set.insert(origin.to_string());
        }
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use serde_json::json;

    fn sha(bytes: &[u8]) -> String {
        hex::encode(Sha256::digest(bytes))
    }

    /// An encrypted file and its library item, the way the phone makes them.
    pub(crate) fn encrypted(plain: &[u8], source: &str) -> (Vec<u8>, Value) {
        let (key, nonce) = ([7u8; 32], [9u8; 12]);
        let cipher = Aes256Gcm::new(Key::<Aes256Gcm>::from_slice(&key));
        let sealed = cipher.encrypt(Nonce::from_slice(&nonce), plain).unwrap();
        let b64 = base64::engine::general_purpose::STANDARD;
        let item = json!({
            "id": "i1", "source": source, "localId": "l1", "date": "2026-01-02",
            "blobUrl": format!("https://phone.lan/{}", sha(&sealed)),
            "blossomOrigin": "https://phone.lan",
            "sha256": sha(plain), "encryptedSha256": sha(&sealed),
            "sizeBytes": plain.len(), "contentType": "image/jpeg",
            "encryption": {"algorithm": "AES-256-GCM", "keyBase64": b64.encode(key), "nonceBase64": b64.encode(nonce)}
        });
        (sealed, item)
    }

    async fn run(library: Value, blob: Result<Vec<u8>, String>) -> MediaFiles {
        fetch_media(Some(&library), move |_, _| {
            let blob = blob.clone();
            async move { blob }
        })
        .await
    }

    #[tokio::test]
    async fn files_are_decrypted_and_checked() {
        let (sealed, item) = encrypted(b"synthetic picture", "cardio_route");
        let got = run(json!({"items": [item]}), Ok(sealed)).await;
        assert_eq!(got.listed, 1);
        assert!(got.missing.is_empty(), "{:?}", got.missing);
        assert_eq!(got.files[&sha(b"synthetic picture")], b"synthetic picture");
        assert_eq!(got.by_source["cardio_route"], 1);
    }

    #[tokio::test]
    async fn every_kind_of_failure_is_listed_with_its_reason() {
        let (sealed, item) = encrypted(b"synthetic picture", "body_tracker");
        let mut altered = sealed.clone();
        altered[0] ^= 1;
        let with = |path: &str, value: Value| {
            let mut changed = item.clone();
            *changed.pointer_mut(path).unwrap() = value;
            json!({ "items": [changed] })
        };
        let zero_key = base64::engine::general_purpose::STANDARD.encode([0u8; 32]);
        let whole = json!({"items": [item.clone()]});
        let cases = [
            (whole.clone(), Err("offline".to_string()), "offline"),
            (whole, Ok(altered), "encrypted file"),
            (
                with("/encryption/keyBase64", json!(zero_key)),
                Ok(sealed.clone()),
                "decrypt",
            ),
            (
                with("/encryption/keyBase64", json!("AA")),
                Ok(sealed.clone()),
                "key",
            ),
            (
                with("/encryption/algorithm", json!("ROT13")),
                Ok(sealed.clone()),
                "ROT13",
            ),
            (
                with("/sha256", json!("0".repeat(64))),
                Ok(sealed.clone()),
                "decrypted file",
            ),
            (
                with("/sha256", json!("../../etc")),
                Ok(sealed.clone()),
                "sha256",
            ),
        ];
        for (library, blob, reason) in cases {
            let got = run(library, blob).await;
            assert!(got.files.is_empty(), "{reason}");
            assert_eq!(got.missing.len(), 1, "{reason}");
            assert!(
                got.missing[0].reason.contains(reason),
                "{reason}: {}",
                got.missing[0].reason
            );
            assert_eq!(got.missing[0].source.as_deref(), Some("body_tracker"));
        }
    }

    #[tokio::test]
    async fn no_library_means_no_files_and_an_odd_item_is_not_skipped() {
        let none = fetch_media(None, |_, _| async { Ok(vec![]) }).await;
        assert_eq!((none.listed, none.missing.len()), (0, 0));
        let odd = run(json!({"items": ["what"]}), Ok(vec![])).await;
        assert_eq!((odd.listed, odd.missing.len()), (1, 1));
    }

    #[tokio::test]
    async fn an_unreachable_address_is_tried_once() {
        // Nothing listens on port 1.
        let fetcher = BlobFetcher::new(
            vec![BlobOrigin {
                origin: "http://127.0.0.1:1".into(),
                accept_invalid_tls: false,
            }],
            |_| false,
        );
        let hash = "a".repeat(64);
        let first = fetcher
            .fetch("ftp://phone.lan/x".into(), hash.clone())
            .await
            .unwrap_err();
        let second = fetcher
            .fetch("ftp://phone.lan/x".into(), hash)
            .await
            .unwrap_err();
        assert!(first.contains("unreachable"), "{first}");
        assert!(second.contains("not tried again"), "{second}");
    }
}
