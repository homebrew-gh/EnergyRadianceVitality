/** Reading the "Export everything" zip (docs/EXPORT_FORMAT.md). */

export type ExportTypeCounts = {
  /** What the apps show once split data is put back together; null for types never split. */
  items: number | null;
  records: number;
  live: number;
  tombstoned: number;
  failed: number;
  deleted_by_kind5: number;
  versions: number;
  /** Entries of each list inside the live records. */
  entries: Record<string, number>;
  first_day: string | null;
  last_day: string | null;
};

export type ExportListSummary = {
  days_with_items?: number;
  whole_and_split_days?: string[];
  repeated_differing?: number;
  without_id?: number;
  leftover?: number;
  deleted?: number;
};

/** The parts of manifest.json the Settings page shows. */
export type ExportManifest = {
  format: number;
  exported_at: string;
  complete: boolean;
  problems: string[];
  relays: { url: string; complete: boolean; errors: string[]; events_exported: number }[];
  counts: {
    by_type: Record<string, ExportTypeCounts>;
    records: number;
    raw_events: number;
    deletion_events: number;
    failures: number;
  };
  lists: Record<string, ExportListSummary>;
  files: {
    listed: number;
    exported: number;
    by_source: Record<string, number>;
    missing: { source: string | null; date: string | null; reason: string }[];
  };
  browser: { included: boolean; workout_drafts: number };
};

/** In the order the app shows them. */
const TYPE_LABELS: Record<string, string> = {
  "weight/day": "Weight workouts",
  "cardio/day": "Cardio sessions",
  "workouts/library": "Workout library",
  "programs/master": "Programs",
  "weight/routines": "Weight routines",
  "cardio/routines": "Cardio routines",
  "stretching/routines": "Stretch routines",
  "weight/exercises": "Weight exercises",
  "stretching/day": "Stretching",
  "sauna/day": "Sauna",
  "cold/day": "Cold",
  "light/day": "Light therapy",
  "light/list": "Light devices",
  "supplements/day": "Supplement log",
  "supplements/list": "Supplements",
  "fasting/day": "Fasting",
  "fasting/state": "Fasting state",
  "body_tracker/day": "Body tracker days",
  "body_tracker/settings": "Body tracker settings",
  equipment: "Equipment",
  "training-profile": "Training profile",
  "standards/results": "Standards results",
  "standards/custom": "Custom standards",
  "coach/review": "Coach review",
  "coach/review/week": "Weekly coach reviews",
  "media/library": "Media library",
  settings: "App settings",
};

export type ExportCountRow = {
  type: string;
  label: string;
  count: string;
  /** Relay events of this type whose latest version could not be read. */
  unreadable: number;
  days: string | null;
};

/** One number per type, or each inner list's own when a record holds several. */
function countText(c: ExportTypeCounts): string {
  if (c.items != null) return String(c.items);
  const lists = Object.entries(c.entries);
  if (lists.length === 0) return String(c.live);
  if (lists.length === 1) return String(lists[0][1]);
  return lists.map(([name, n]) => `${name}: ${n}`).join(", ");
}

function daysText(c: ExportTypeCounts, days: number | undefined): string | null {
  if (!c.first_day || !c.last_day) return null;
  const span = `${c.first_day} to ${c.last_day}`;
  return days == null ? span : `${days} ${days === 1 ? "day" : "days"}, ${span}`;
}

export function exportCountRows(manifest: ExportManifest): ExportCountRow[] {
  const known = Object.keys(TYPE_LABELS);
  const rank = (type: string) => (known.includes(type) ? known.indexOf(type) : known.length);
  return Object.entries(manifest.counts.by_type)
    .map(([type, c]) => ({
      type,
      label: TYPE_LABELS[type] ?? type,
      count: countText(c),
      unreadable: c.failed,
      days: daysText(c, manifest.lists[type]?.days_with_items),
    }))
    .sort((a, b) => rank(a.type) - rank(b.type) || a.type.localeCompare(b.type));
}

/** Things worth knowing when comparing counts that do not make an export incomplete. */
export function exportNotes(manifest: ExportManifest): string[] {
  const notes: string[] = [];
  const plural = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;
  for (const [type, list] of Object.entries(manifest.lists)) {
    const label = TYPE_LABELS[type] ?? type;
    const both = list.whole_and_split_days ?? [];
    if (both.length > 0) {
      notes.push(
        `${label}: the relay has both a whole log and separate ones for ${both.join(", ")}. A workout you deleted on such a day can still be counted here.`,
      );
    }
    if (list.repeated_differing) {
      notes.push(
        `${label}: ${plural(list.repeated_differing, "older copy differs", "older copies differ")} from the one counted. Both are in the export.`,
      );
    }
    if (list.without_id) {
      notes.push(`${label}: ${plural(list.without_id, "entry has", "entries have")} no id.`);
    }
    if (list.leftover) {
      notes.push(
        `${label}: ${plural(list.leftover, "leftover workout", "leftover workouts")} the apps do not show, kept in the export but not counted.`,
      );
    }
    if (list.deleted) {
      notes.push(
        `${label}: ${plural(list.deleted, "deleted workout is", "deleted workouts are")} still on the relay, kept in the export as deleted and not counted.`,
      );
    }
  }
  if (manifest.browser.workout_drafts > 0) {
    notes.push(
      `${plural(manifest.browser.workout_drafts, "unpublished draft", "unpublished drafts")} from this browser included. A draft only exists in the browser it was made in.`,
    );
  }
  return notes;
}

const STORAGE_KEY = /^erv[-.:]/;

/**
 * Everything ERV keeps in this browser, as stored: unpublished workout drafts, cached coach
 * reviews and preferences. Null when the browser blocks access, so the export can say so.
 */
export function collectBrowserStorage(storage?: Storage): Record<string, string> | null {
  try {
    const from = storage ?? window.localStorage;
    const out: Record<string, string> = {};
    for (let index = 0; index < from.length; index += 1) {
      const key = from.key(index);
      if (!key || !STORAGE_KEY.test(key)) continue;
      const text = from.getItem(key);
      if (text != null) out[key] = text;
    }
    return out;
  } catch {
    return null;
  }
}

function u16(b: Uint8Array, at: number): number {
  return b[at] | (b[at + 1] << 8);
}

function u32(b: Uint8Array, at: number): number {
  return (b[at] | (b[at + 1] << 8) | (b[at + 2] << 16) | (b[at + 3] << 24)) >>> 0;
}

/**
 * One entry of a zip written without compression (method STORE), as the export
 * is. Returns null when the entry is missing or compressed.
 */
export function readStoredZipEntry(zip: Uint8Array, name: string): Uint8Array | null {
  if (zip.length < 22) return null;
  const eocd = zip.length - 22;
  if (u32(zip, eocd) !== 0x06054b50) return null;
  const count = u16(zip, eocd + 10);
  let p = u32(zip, eocd + 16);
  const decoder = new TextDecoder();
  for (let i = 0; i < count; i += 1) {
    if (u32(zip, p) !== 0x02014b50) return null;
    const method = u16(zip, p + 10);
    const size = u32(zip, p + 20);
    const nameLen = u16(zip, p + 28);
    const extraLen = u16(zip, p + 30);
    const commentLen = u16(zip, p + 32);
    const local = u32(zip, p + 42);
    if (decoder.decode(zip.subarray(p + 46, p + 46 + nameLen)) === name) {
      if (method !== 0 || u32(zip, local) !== 0x04034b50) return null;
      const dataAt = local + 30 + u16(zip, local + 26) + u16(zip, local + 28);
      return zip.subarray(dataAt, dataAt + size);
    }
    p += 46 + nameLen + extraLen + commentLen;
  }
  return null;
}

export function readExportManifest(zip: Uint8Array): ExportManifest | null {
  const bytes = readStoredZipEntry(zip, "manifest.json");
  if (!bytes) return null;
  try {
    return JSON.parse(new TextDecoder().decode(bytes)) as ExportManifest;
  } catch {
    return null;
  }
}

/** Hand bytes to the browser as a file download. */
export function saveDownload(buffer: ArrayBuffer, fileName: string) {
  const url = URL.createObjectURL(new Blob([buffer], { type: "application/zip" }));
  const anchor = document.createElement("a");
  anchor.href = url;
  anchor.download = fileName;
  anchor.rel = "noopener";
  document.body.appendChild(anchor);
  anchor.click();
  anchor.remove();
  // Give the browser time to start the download before freeing the bytes.
  window.setTimeout(() => URL.revokeObjectURL(url), 60_000);
}
