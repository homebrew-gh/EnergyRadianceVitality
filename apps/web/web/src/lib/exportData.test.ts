import { describe, expect, it } from "vitest";
import {
  collectBrowserStorage,
  exportCountRows,
  exportNotes,
  readExportManifest,
  readStoredZipEntry,
  type ExportManifest,
  type ExportTypeCounts,
} from "./exportData";

/** A zip as the server writes it: every entry stored uncompressed. */
function storedZip(entries: Record<string, string>, method = 0): Uint8Array {
  const encoder = new TextEncoder();
  const out: number[] = [];
  const central: number[] = [];
  const u16 = (n: number) => [n & 255, (n >>> 8) & 255];
  const u32 = (n: number) => [...u16(n & 0xffff), ...u16(n >>> 16)];
  for (const [name, text] of Object.entries(entries)) {
    const nameBytes = encoder.encode(name);
    const data = encoder.encode(text);
    const local = out.length;
    const shared = [
      ...[20, 0, 0, 0],
      ...u16(method),
      ...u32(0),
      ...u32(0),
      ...u32(data.length),
      ...u32(data.length),
      ...u16(nameBytes.length),
      ...u16(0),
    ];
    out.push(...u32(0x04034b50), ...shared, ...nameBytes, ...data);
    central.push(...u32(0x02014b50), 20, 0, ...shared);
    central.push(...u16(0), ...u16(0), ...u16(0), ...u32(0), ...u32(local), ...nameBytes);
  }
  const count = Object.keys(entries).length;
  const at = out.length;
  out.push(...central, ...u32(0x06054b50), ...u32(0), ...u16(count), ...u16(count));
  out.push(...u32(central.length), ...u32(at), ...u16(0));
  return new Uint8Array(out);
}

function counts(over: Partial<ExportTypeCounts>): ExportTypeCounts {
  return {
    items: null,
    records: 1,
    live: 1,
    tombstoned: 0,
    failed: 0,
    deleted_by_kind5: 0,
    versions: 1,
    entries: {},
    first_day: null,
    last_day: null,
    ...over,
  };
}

function manifest(over: Partial<ExportManifest>): ExportManifest {
  return {
    format: 1,
    exported_at: "2026-01-02T03:04:05Z",
    complete: true,
    problems: [],
    relays: [],
    counts: { by_type: {}, records: 0, raw_events: 0, deletion_events: 0, failures: 0 },
    lists: {},
    files: { listed: 0, exported: 0, by_source: {}, missing: [] },
    browser: { included: true, workout_drafts: 0 },
    ...over,
  };
}

function fakeStorage(entries: Record<string, string>): Storage {
  const keys = Object.keys(entries);
  return {
    length: keys.length,
    key: (index: number) => keys[index] ?? null,
    getItem: (key: string) => entries[key] ?? null,
  } as unknown as Storage;
}

describe("the browser's own data", () => {
  it("takes every ERV key as stored and nothing else", () => {
    const draft = '{ "w1": {"name":"Draft"} }';
    expect(
      collectBrowserStorage(
        fakeStorage({
          "erv-workout-drafts:npub1x": draft,
          "erv.sidebarCollapsed": "1",
          "someone-elses-key": "no",
        }),
      ),
    ).toEqual({ "erv-workout-drafts:npub1x": draft, "erv.sidebarCollapsed": "1" });
  });

  it("says when storage is blocked instead of looking empty", () => {
    const blocked = {
      get length(): number {
        throw new Error("blocked");
      },
    } as unknown as Storage;
    expect(collectBrowserStorage(blocked)).toBeNull();
  });
});

describe("reading the export zip", () => {
  it("reads an entry by name, whatever its place in the zip", () => {
    const zip = storedZip({ "raw.jsonl": "é\n", "manifest.json": '{"format":1}' });
    expect(new TextDecoder().decode(readStoredZipEntry(zip, "raw.jsonl")!)).toBe("é\n");
    expect(readExportManifest(zip)).toEqual({ format: 1 });
  });

  it("returns null for a missing entry, a compressed one, or something that is no zip", () => {
    expect(readStoredZipEntry(storedZip({ a: "x" }), "b")).toBeNull();
    expect(readStoredZipEntry(storedZip({ a: "x" }, 8), "a")).toBeNull();
    expect(readStoredZipEntry(new Uint8Array(100), "a")).toBeNull();
    expect(readExportManifest(storedZip({ "manifest.json": "{oops" }))).toBeNull();
  });
});

describe("what Settings shows", () => {
  it("counts what the pages show, in app order, unknown types last", () => {
    const rows = exportCountRows(
      manifest({
        counts: {
          by_type: {
            "future/thing": counts({ live: 2 }),
            "workouts/library": counts({ items: 7, records: 9 }),
            "weight/routines": counts({ entries: { routines: 4 } }),
            "weight/day": counts({
              items: 12,
              records: 5,
              failed: 1,
              entries: { workouts: 13 },
              first_day: "2026-01-02",
              last_day: "2026-03-04",
            }),
          },
          records: 0,
          raw_events: 0,
          deletion_events: 0,
          failures: 0,
        },
        lists: { "weight/day": { days_with_items: 5 } },
      }),
    );
    expect(rows.map((r) => [r.label, r.count, r.unreadable])).toEqual([
      ["Weight workouts", "12", 1],
      ["Workout library", "7", 0],
      ["Weight routines", "4", 0],
      ["future/thing", "2", 0],
    ]);
    expect(rows[0].days).toBe("5 days, 2026-01-02 to 2026-03-04");
  });

  it("explains things that can make a count differ from the screen", () => {
    const notes = exportNotes(
      manifest({
        lists: {
          "weight/day": { whole_and_split_days: ["2026-01-02"], repeated_differing: 1, without_id: 0 },
          "workouts/library": { leftover: 2, deleted: 1 },
        },
        browser: { included: true, workout_drafts: 3 },
      }),
    ).join("\n");
    expect(notes).toContain("2026-01-02");
    expect(notes).toContain("2 leftover");
    expect(notes).toContain("3 unpublished drafts");
    expect(exportNotes(manifest({}))).toEqual([]);
  });
});
