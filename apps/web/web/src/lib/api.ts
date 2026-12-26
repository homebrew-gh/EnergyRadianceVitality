import { ApiError } from "./apiError";

export { ApiError };

export type DetectedRelayOption = {
  label: string;
  internal: string;
  suggested: string | null;
};

export type AuthStatus = {
  has_state: boolean;
  unlocked: boolean;
  passphrase_set?: boolean;
  npub?: string | null;
  relay_url?: string | null;
  relay_urls?: string[];
  detected_relay_url?: string | null;
  detected_relay_label?: string | null;
  detected_relays?: DetectedRelayOption[];
  suggested_relay_url?: string | null;
  relay_prefill_url?: string | null;
};

export type AppDataFetchMeta = {
  relay_events_fetched: number;
  relay_fetch_limit: number;
  relay_fetch_possibly_truncated: boolean;
  relay_urls_queried: string[];
  training_weight_day_logs_on_relay: number;
  training_cardio_day_logs_on_relay: number;
  /** False when the server's workout-library lookup did not finish (older servers omit it). */
  workout_library_complete?: boolean;
};

export type AppDataListResponse = {
  records: AppDataRecord[];
  meta: AppDataFetchMeta;
};

export type AppDataRecord = {
  event_id: string;
  d_tag?: string | null;
  /** Event `created_at` (unix seconds). */
  created_at?: number;
  ciphertext: string;
  plaintext?: string | null;
  decrypt_error?: string | null;
};

export type OutboxFailedItem = {
  id: number;
  label: string;
  error: string;
};

export type OutboxStatus = {
  pending: number;
  failed: number;
  failed_items: OutboxFailedItem[];
};

export type BlossomStatus = {
  available: boolean;
  auth_verified: boolean;
  origin?: string | null;
  derived_from_relay_url?: string | null;
  message: string;
};

export type SetupBody = {
  nsec: string;
  passphrase?: string;
  relay_url?: string;
};

export type RelaySettingsBody = {
  relay_url?: string;
  relay_urls?: string[];
};

export type RelaySettings = {
  relay_url: string;
  relay_urls: string[];
};

export type AiProvider = "OFF" | "MAPLE" | "OPENAI_COMPAT";
export type AiKeyMode = "PROXY_HELD" | "ERV_SEALED";
export type AiContextLevel = "MINIMAL" | "STANDARD" | "FULL";

export type DetectedAiEndpoint = {
  label: string;
  provider: string;
  base_url: string;
};

export type AiSettings = {
  enabled: boolean;
  provider: AiProvider;
  base_url: string;
  key_mode: AiKeyMode;
  api_key_masked: string | null;
  has_sealed_api_key: boolean;
  analysis_model_id: string;
  generation_model_id: string;
  context_level: AiContextLevel;
  always_show_context_preview: boolean;
  timeout_seconds: number;
  detected_endpoints: DetectedAiEndpoint[];
  /** On ERV's own server only an admin sets the coach up. */
  can_edit?: boolean;
  /** Who this person chose, on ERV's own server. */
  coach?: CoachChoice;
};

export type CoachChoice = "MAPLE" | "AGENT" | "OFF";

export type AiSettingsUpdate = {
  enabled: boolean;
  provider: AiProvider;
  base_url: string;
  key_mode: AiKeyMode;
  api_key?: string;
  clear_api_key?: boolean;
  analysis_model_id: string;
  generation_model_id: string;
  context_level: AiContextLevel;
  always_show_context_preview: boolean;
};

export type AiTestRequest = {
  base_url: string;
  key_mode: AiKeyMode;
  api_key?: string;
};

export type AiTestResult = {
  reachable: boolean;
  health_ok: boolean;
  auth_ok: boolean;
  models: string[];
  error?: string | null;
};

export type AiModelsResult = {
  models: string[];
  error?: string | null;
};

export type UnlockBody = {
  passphrase: string;
};

export type RecoverBody = {
  nsec: string;
  passphrase?: string;
};

export type PassphraseBody = {
  passphrase?: string;
};

export type WipeBody = {
  passphrase?: string;
  confirmation: string;
};

let unauthorizedHandler: (() => void) | null = null;

export function setUnauthorizedHandler(handler: (() => void) | null) {
  unauthorizedHandler = handler;
}

async function request<T>(
  path: string,
  init?: RequestInit & { json?: unknown },
): Promise<T> {
  const headers = new Headers(init?.headers);
  let body: BodyInit | undefined = init?.body ?? undefined;
  if (init?.json !== undefined) {
    headers.set("Content-Type", "application/json");
    body = JSON.stringify(init.json);
  }
  headers.set("Accept", "application/json");
  const res = await fetch(path, {
    ...init,
    headers,
    body,
    credentials: "same-origin",
  });
  const text = await res.text();
  let parsed: unknown = undefined;
  if (text.length > 0) {
    try {
      parsed = JSON.parse(text);
    } catch {
      parsed = { error: text };
    }
  }
  if (!res.ok) {
    const msg =
      (parsed as { error?: string } | undefined)?.error ??
      `${res.status} ${res.statusText}`;
    if (res.status === 401 && unauthorizedHandler) unauthorizedHandler();
    throw new ApiError(res.status, msg);
  }
  return parsed as T;
}

/** The export zip. Errors come back as JSON, the file as bytes. */
async function exportEverything(
  browser: Record<string, string> | null,
): Promise<{ fileName: string; buffer: ArrayBuffer }> {
  const res = await fetch("/api/export", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ browser }),
    credentials: "same-origin",
    cache: "no-store",
  });
  if (!res.ok) {
    const body = (await res.json().catch(() => null)) as { error?: string } | null;
    if (res.status === 401 && unauthorizedHandler) unauthorizedHandler();
    throw new ApiError(res.status, body?.error ?? `${res.status} ${res.statusText}`);
  }
  const name = /filename="([^"]+)"/.exec(res.headers.get("content-disposition") ?? "")?.[1];
  return { fileName: name ?? "erv-relay-export.zip", buffer: await res.arrayBuffer() };
}

export const api = {
  exportEverything,
  health: () => request<{ ok: boolean }>("/api/health"),
  authStatus: () => request<AuthStatus>("/api/auth/status"),
  authSetup: (body: SetupBody) =>
    request<AuthStatus>("/api/auth/setup", { method: "POST", json: body }),
  authUnlock: (body: UnlockBody) =>
    request<AuthStatus>("/api/auth/unlock", { method: "POST", json: body }),
  authRecover: (body: RecoverBody) =>
    request<AuthStatus>("/api/auth/recover", { method: "POST", json: body }),
  authPassphrase: (body: PassphraseBody) =>
    request<AuthStatus>("/api/auth/passphrase", { method: "POST", json: body }),
  authLock: () =>
    request<{ ok: boolean }>("/api/auth/lock", { method: "POST" }),
  authWipe: (body: WipeBody) =>
    request<{ ok: boolean }>("/api/auth/wipe", { method: "POST", json: body }),
  getRelaySettings: () => request<RelaySettings>("/api/settings/relay"),
  updateRelaySettings: (body: RelaySettingsBody) =>
    request<RelaySettings>("/api/settings/relay", {
      method: "PUT",
      json: body,
    }),
  getAiSettings: () => request<AiSettings>("/api/ai/settings"),
  updateAiSettings: (body: AiSettingsUpdate) =>
    request<AiSettings>("/api/ai/settings", { method: "PUT", json: body }),
  testAiConnection: (body: AiTestRequest) =>
    request<AiTestResult>("/api/ai/test", { method: "POST", json: body }),
  aiModels: () => request<AiModelsResult>("/api/ai/models"),
  listAppData: () => request<AppDataListResponse>("/api/nostr/app-data"),
  /** `seen` is the reading the page started from. Only ERV's own server uses it. */
  publishAppData: ({ d_tag, plaintext }: { d_tag: string; plaintext: string; seen?: string }) =>
    request<{ event_id: string }>("/api/nostr/app-data", {
      method: "POST",
      json: { d_tag, plaintext },
    }),
  relayConnection: () =>
    request<{ connected: boolean; message?: string | null }>(
      "/api/nostr/connection",
    ),
  outboxStatus: () => request<OutboxStatus>("/api/nostr/outbox"),
  blossomStatus: () => request<BlossomStatus>("/api/media/blossom-status"),
  outboxRetry: () =>
    request<OutboxStatus>("/api/nostr/outbox/retry", { method: "POST" }),
  outboxClear: () =>
    request<OutboxStatus>("/api/nostr/outbox/clear", { method: "POST" }),
};

export function relayHost(url: string | null | undefined): string {
  if (!url) return "no relay";
  try {
    return new URL(url).host || url;
  } catch {
    return url;
  }
}
