/**
 * The server's records as the entries the pages know, and back (SCHEMA §8.4). The same table as
 * `server/src/import/map.rs`; `shared/test-cases/entries.json` holds the two to each other (H10).
 */
export type Entry = Record<string, unknown>;

/** A record as `/api/v1` gives it: its own fields, and what it keeps beside them. */
export type Row = {
  id: string;
  type: string;
  version: number;
  owner_user_id: string;
  external_id: string | null;
  updated_utc: string;
  extensions: Entry;
  [field: string]: unknown;
};

/** Each type's pairs, `entry key:record field`. `@` is a time, `*` the whole entry, `+` what is left of it. */
const TABLE: Record<string, string> = {
  exercise:
    "name:name muscleGroup:muscle_group pushOrPull:push_or_pull equipment:equipment exercisePackId:exercise_pack_id hiitCapable:hiit_capable timePerSetCapable:time_per_set_capable repPerSetCapable:rep_per_set_capable",
  stretch:
    "name:name category:category requiresBothSides:requires_both_sides defaultHoldSeconds:default_hold_seconds procedure:procedure targetBodyParts:target_body_parts muscleGroups:muscle_groups",
  cardio_activity:
    "name:name displayName:name optionalMet:optional_met section:section offersHiitIntervalTemplate:offers_hiit_interval_template supportsTreadmillModality:supports_treadmill_modality",
  workout: "name:name description:description sourceLabel:source_label tags:tags segments:segments",
  program: "name:name description:description sourceLabel:source_label weeklySchedule:weekly_schedule",
  program_mark: "date:date programId:program_id blockId:block_id item:item done:done",
  weight_routine: "name:name exerciseIds:exercise_ids notes:notes",
  cardio_routine:
    "name:name activity:activity modality:modality treadmill:treadmill targetDurationMinutes:target_duration_minutes steps:steps repeatDays:repeat_days notes:notes",
  cardio_quick_launch:
    "name:name activity:activity modality:modality treadmill:treadmill timerMode:timer_mode countDownMinutes:count_down_minutes outdoorPaceSpeed:outdoor_pace_speed outdoorPaceSpeedUnit:outdoor_pace_speed_unit defaultRuckLoadKg:default_ruck_load_kg",
  stretch_routine:
    "name:name stretchIds:stretch_ids holdSecondsPerStretch:hold_seconds_per_stretch holdSecondsByStretchId:hold_seconds_by_stretch gapSeconds:gap_seconds settleAndRest:settle_and_rest",
  weight_workout:
    "date:date source:source startedAtEpochSeconds:@started_utc finishedAtEpochSeconds:@finished_utc durationSeconds:duration_seconds routineId:routine_id routineName:routine_name entries:entries estimatedKcal:estimated_kcal heartRate:heart_rate heartRateExerciseSegments:heart_rate_exercise_segments",
  cardio_session:
    "date:date activity:activity modality:modality treadmill:treadmill source:source startEpochSeconds:@started_utc endEpochSeconds:@ended_utc loggedAtEpochSeconds:@logged_utc durationMinutes:duration_minutes distanceMeters:distance_meters estimatedKcal:estimated_kcal elevationGainMeters:elevation_gain_meters elevationLossMeters:elevation_loss_meters ruckLoadKg:ruck_load_kg routineId:routine_id routineName:routine_name segments:segments splits:splits erg:erg heartRate:heart_rate routeImageUrl:route_image_url",
  stretch_session: "date:date loggedAtEpochSeconds:@logged_utc totalMinutes:total_minutes routineId:routine_id routineName:routine_name stretchIds:stretch_ids",
  workout_run:
    "date:date workoutId:workout_id workoutName:workout_name displayRef:display_ref startedAtEpochSeconds:@started_utc finishedAtEpochSeconds:@finished_utc heartRate:heart_rate",
  unified_session:
    "date:date routineId:routine_id routineName:routine_name displayRef:display_ref startedAtEpochSeconds:@started_utc finishedAtEpochSeconds:@finished_utc heartRate:heart_rate *:session",
  unified_routine: "name:name *:routine",
  heat_cold_session: "date:date mode:mode durationSeconds:duration_seconds tempValue:temp_value tempUnit:temp_unit loggedAtEpochSeconds:@logged_utc contrastId:contrast_id",
  light_device:
    "name:name brand:brand deviceType:device_type wavelengths:wavelengths powerOutput:power_output recommendedDurationMinutes:recommended_duration_minutes notes:notes",
  light_routine: "name:name timeOfDay:time_of_day durationMinutes:duration_minutes deviceId:device_id repeatDays:repeat_days notes:notes",
  light_session: "date:date minutes:minutes deviceId:device_id deviceName:device_name routineId:routine_id routineName:routine_name loggedAtEpochSeconds:@logged_utc",
  supplement: "name:name brand:brand dosagePlan:dosage_plan notes:notes productId:product_id info:info",
  supplement_routine: "name:name timeOfDay:time_of_day steps:steps notes:notes",
  supplement_log: "date:date kind:kind routineId:routine_id routineName:routine_name takenAtEpochSeconds:@taken_utc stepIntakes:intakes",
  fast: "kind:kind status:status startedAtEpochSeconds:@started_utc targetEndEpochSeconds:@target_end_utc endedAtEpochSeconds:@ended_utc targetDays:target_days targetHours:target_hours fastingHours:fasting_hours eatingHours:eating_hours protocolLabel:protocol_label mood:mood weight:weight notes:notes",
  body_day: "date:date weightKg:weight_kg measurementsCm:measurements_cm note:note",
  reminder: "routineId:routine_id routineName:routine_name enabled:enabled hour:hour minute:minute frequency:frequency repeatDays:repeat_days",
  goal: "title:title metricType:metric_type target:target cardioFilter:cardio_filter selected:selected",
  equipment: "name:name catalogKind:catalog_kind modalities:modalities +:details",
  training_profile: "*:profile",
  standard: "name:name description:description source:source events:events",
  standard_result: "date:date standardId:standard_id eventId:event_id value:value note:note",
  coach_review:
    "kind:kind weekStart:week_start periodLabel:period_label periodStart:period_start periodEnd:period_end generatedAtEpochSeconds:@generated_utc weightUnit:weight_unit model:model promptVersion:prompt_version review:review liftTargets:lift_targets",
};

/** What the app takes a missing key to mean, for the fields a record must have. */
const WHEN_MISSING: Record<string, Entry> = {
  cardio_routine: { modality: "OUTDOOR" },
  cardio_quick_launch: { modality: "OUTDOOR", timerMode: "COUNT_UP" },
  cardio_session: { modality: "OUTDOOR", source: "MANUAL" },
  stretch_session: { totalMinutes: 0 },
  light_device: { deviceType: "RED_NIR" },
  light_routine: { timeOfDay: "MORNING", durationMinutes: 15 },
  supplement_routine: { timeOfDay: "MORNING" },
  fast: { status: "ACTIVE", kind: "EXTENDED" },
  reminder: { enabled: false, hour: 8, minute: 0, frequency: "DAILY" },
  equipment: { catalogKind: "MANUAL" },
  coach_review: { kind: "review", review: {} },
  supplement_log: { stepIntakes: [] },
  program_mark: { done: false },
};

type Pair = { key: string; field: string; time: boolean };
const PAIRS: Record<string, Pair[]> = Object.fromEntries(
  Object.entries(TABLE).map(([type, text]) => [
    type,
    text.split(" ").map((p) => {
      const [key, field] = p.split(":") as [string, string];
      return { key, field: field.replace("@", ""), time: field.startsWith("@") };
    }),
  ]),
);
export const TYPES = Object.keys(TABLE);

const IMPORTED = "imported";
/** Keys the server reads as something else, or drops, when a body has them. */
const NOT_FREE = new Set(["visibility", "external_id", "expected_version", "links", "files", "remove_files", "photos_on_phone", "gpsTrack", "gps_track", "heartRate", IMPORTED]);

export const isObject = (v: unknown): v is Entry => v !== null && typeof v === "object" && !Array.isArray(v);
export const utcOf = (epoch: number) => new Date(epoch * 1000).toISOString();
export const epochOf = (utc: unknown) => Math.floor(Date.parse(String(utc)) / 1000);

/** The id the apps know a record by (SCHEMA §1.3). */
export const appId = (row: Pick<Row, "id" | "external_id">) => (row.external_id?.startsWith("client:") ? row.external_id.slice("client:".length) : row.id);

/** The record's body for one entry. */
export function bodyOf(type: string, entry: Entry): Entry {
  const pairs = PAIRS[type]!;
  const whole = pairs.find((p) => p.key === "*" || p.key === "+");
  const body: Entry = {};
  const imported: Entry = {};
  for (const [k, v] of Object.entries(entry)) {
    if (k === "id") continue;
    const pair = pairs.find((p) => p.key === k);
    if (!pair) {
      if (whole) continue;
      const free = /[A-Z]/.test(k) && !NOT_FREE.has(k);
      (free ? body : imported)[k] = v;
      continue;
    }
    if (v === null || v === undefined) continue;
    const time = pair.time && typeof v === "number" && Number.isFinite(new Date(v * 1000).getTime());
    if (!(pair.field in body) && (!pair.time || time)) body[pair.field] = pair.time ? utcOf(v as number) : v;
    else imported[k] = v;
  }
  for (const [key, v] of Object.entries(WHEN_MISSING[type] ?? {})) {
    const { field } = pairs.find((p) => p.key === key)!;
    if (!(field in body)) body[field] = v;
  }
  if (whole?.key === "*") body[whole.field] = entry;
  if (whole?.key === "+") {
    body[whole.field] = Object.fromEntries(Object.entries(entry).filter(([k]) => k !== "id" && !pairs.some((p) => p.key === k)));
  }
  if (Object.keys(imported).length) body[IMPORTED] = imported;
  return body;
}

/** The entry again, from the record. Keys that were null or missing are left out. */
export function entryOf(row: Pick<Row, "id" | "type" | "external_id" | "extensions"> & Entry): Entry {
  const pairs = PAIRS[row.type]!;
  const whole = pairs.find((p) => p.key === "*");
  if (whole) return isObject(row[whole.field]) ? { ...(row[whole.field] as Entry) } : {};
  const out: Entry = { id: appId(row) };
  const taken = new Set<string>();
  for (const { key, field, time } of pairs) {
    const v = row[field];
    if (v === null || v === undefined || taken.has(field)) continue;
    if (key === "+") Object.assign(out, v);
    else {
      taken.add(field);
      out[key] = time ? epochOf(v) : v;
    }
  }
  for (const [k, v] of Object.entries(row.extensions ?? {})) {
    if (k === IMPORTED && isObject(v)) Object.assign(out, v);
    else if (v !== null) out[k] = v;
  }
  return out;
}

/** Whether two JSON values say the same. A key that is missing and one that is null are alike. */
export function same(a: unknown, b: unknown): boolean {
  if (a === b || (a == null && b == null)) return true;
  if (Array.isArray(a) && Array.isArray(b)) return a.length === b.length && a.every((v, i) => same(v, b[i]));
  if (isObject(a) && isObject(b)) return [...new Set([...Object.keys(a), ...Object.keys(b)])].every((k) => same(a[k], b[k]));
  return false;
}

/**
 * `real` with the change a person made between `was` and `now`, which are how a page showed it and
 * how it left it. What the page doesn't know of `real` stays.
 */
export function withChange(real: unknown, was: unknown, now: unknown): unknown {
  if (same(was, now)) return real;
  if (isObject(real) && isObject(was) && isObject(now)) {
    const out = { ...real };
    for (const k of new Set([...Object.keys(was), ...Object.keys(now)])) {
      if (now[k] === undefined) delete out[k];
      else if (!same(was[k], now[k])) out[k] = withChange(real[k], was[k], now[k]);
    }
    return out;
  }
  if (Array.isArray(real) && Array.isArray(was) && Array.isArray(now)) {
    const id = (v: unknown) => (isObject(v) ? (v.id ?? v.dayOfWeek ?? null) : null);
    const find = (list: unknown[], v: unknown, i: number) => {
      if (id(v) !== null) return list.find((x) => id(x) === id(v));
      return was.length === now.length && real.length === was.length ? list[i] : undefined;
    };
    return now.map((v, i) => {
      const [r, w] = [find(real, v, i), find(was, v, i)];
      return isObject(r) && isObject(w) ? withChange(r, w, v) : v;
    });
  }
  return now;
}
