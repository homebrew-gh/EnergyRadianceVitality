/** Time in heart rate zones, worked out as the phone does (`HeartRateAnalytics.kt`). */
import type { Entry } from "./entries";

export type ZoneInputs = { max: number; resting: number | null; method: "percent_max_hr" | "karvonen_hrr" };

const within = (v: unknown, low: number, high: number): number | null => {
  const n = typeof v === "string" && v.trim() ? Number(v) : v;
  return typeof n === "number" && Number.isInteger(n) && n >= low && n <= high ? n : null;
};

/** The phone's own settings win; the training profile fills in what they leave blank. */
export function zoneInputs(prefs: Entry, profile: Entry): ZoneInputs {
  const age = within(prefs.heart_rate_age_years_v1, 10, 100) ?? within(profile.ageYears, 10, 100);
  const set = within(prefs.heart_rate_max_bpm_v1, 90, 230) ?? within(profile.heartRateMaxBpm, 90, 230);
  const method = String(prefs.heart_rate_zone_method_v1 || profile.heartRateZoneMethod || "").toLowerCase();
  return {
    max: set ?? (age === null ? 175 : Math.min(230, Math.max(90, 220 - age))),
    resting: within(prefs.heart_rate_resting_bpm_v1, 35, 100) ?? within(profile.heartRateRestingBpm, 35, 100),
    method: method === "karvonen_hrr" ? "karvonen_hrr" : "percent_max_hr",
  };
}

const restingOf = (z: ZoneInputs) => z.resting ?? Math.min(90, Math.max(40, Math.trunc(z.max / 4)));
const STARTS = { percent_max_hr: [60, 70, 80, 90], karvonen_hrr: [50, 60, 70, 80] };

/** 0 to 4, for zones 1 to 5. */
export function zoneOf(bpm: number, z: ZoneInputs): number {
  const low = z.method === "karvonen_hrr" ? restingOf(z) : 0;
  const pct = Math.trunc(((bpm - low) * 100) / Math.max(1, z.max - low));
  return STARTS[z.method].filter((s) => pct >= s).length;
}

/** The bpm where zones 2 to 5 start. */
export function zoneStarts(z: ZoneInputs): number[] {
  const low = z.method === "karvonen_hrr" ? restingOf(z) : 0;
  return STARTS[z.method].map((s) => Math.ceil(low + ((z.max - low) * s) / 100));
}

/** Seconds in each zone. Each reading counts until the next one. */
export function zoneSeconds(samples: [epoch: number, bpm: number][], z: ZoneInputs): number[] {
  const out = [0, 0, 0, 0, 0];
  const gaps = samples.slice(1).map(([t], i) => Math.min(6 * 3600, Math.max(0, t - samples[i]![0])));
  const real = gaps.filter((g) => g > 0).sort((a, b) => a - b);
  const last = real[Math.trunc(real.length / 2)] ?? 1;
  samples.forEach(([, bpm], i) => (out[zoneOf(bpm, z)]! += i < gaps.length ? gaps[i]! : last));
  return out;
}
