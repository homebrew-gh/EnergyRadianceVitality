//! ERV's tables (SCHEMA.md §2). The crate's own tables (accounts, files, links, jobs, …) come from
//! `homebrew-server`'s migrations, which always run first.

use homebrew_server::db::Migration;

/// B §4's common columns, in the crate's order (SCHEMA §1.1).
macro_rules! record_columns {
    () => {
        "
  id               TEXT PRIMARY KEY,
  household_id     TEXT NOT NULL REFERENCES households(id) ON DELETE CASCADE,
  owner_user_id    TEXT NOT NULL REFERENCES users(id),
  visibility       TEXT NOT NULL CHECK (visibility IN ('private', 'household')),
  version          INTEGER NOT NULL DEFAULT 1,
  change_seq       INTEGER NOT NULL,
  created_utc      TEXT NOT NULL,
  updated_utc      TEXT NOT NULL,
  deleted_utc      TEXT,
  created_by       TEXT NOT NULL,
  updated_by       TEXT NOT NULL,
  external_id      TEXT,
  extensions_json  TEXT NOT NULL DEFAULT '{}',
  creator_user_id  TEXT NOT NULL REFERENCES users(id),
"
    };
}

/// The three indexes every record table has (SCHEMA §1.1).
macro_rules! record_indexes {
    ($t:literal) => {
        concat!(
            "CREATE UNIQUE INDEX idx_", $t, "_external_id ON ", $t, " (household_id, creator_user_id, external_id)
  WHERE external_id IS NOT NULL AND deleted_utc IS NULL;
CREATE UNIQUE INDEX idx_", $t, "_change_seq ON ", $t, " (change_seq);
CREATE INDEX idx_", $t, "_list ON ", $t, " (household_id, deleted_utc, created_utc DESC, id DESC);
"
        )
    };
}

pub const MIGRATIONS: &[Migration] = &[Migration {
    id: "erv_0001",
    sql: concat!(
        "CREATE TABLE exercises (", record_columns!(), "  name                 TEXT NOT NULL CHECK (length(trim(name)) BETWEEN 1 AND 200),
  muscle_group         TEXT NOT NULL,
  push_or_pull         TEXT NOT NULL CHECK (push_or_pull IN ('push', 'pull')),
  equipment            TEXT NOT NULL CHECK (equipment IN ('barbell','dumbbell','kettlebell','machine','other')),
  exercise_pack_id     TEXT,
  hiit_capable         INTEGER NOT NULL DEFAULT 0,
  time_per_set_capable INTEGER NOT NULL DEFAULT 0,
  rep_per_set_capable  INTEGER NOT NULL DEFAULT 1,
  overrides_catalog    INTEGER NOT NULL DEFAULT 0
);
", record_indexes!("exercises"), "",
        "CREATE TABLE stretches (", record_columns!(), "  name TEXT NOT NULL, category TEXT NOT NULL DEFAULT 'other',
  requires_both_sides INTEGER NOT NULL DEFAULT 0, default_hold_seconds INTEGER,
  procedure TEXT NOT NULL DEFAULT '', target_body_parts_json TEXT NOT NULL DEFAULT '[]',
  muscle_groups_json TEXT NOT NULL DEFAULT '[]', overrides_catalog INTEGER NOT NULL DEFAULT 0
);
", record_indexes!("stretches"), "",
        "CREATE TABLE cardio_activities (", record_columns!(), "  name TEXT NOT NULL, optional_met REAL, section TEXT,
  offers_hiit_interval_template INTEGER NOT NULL DEFAULT 0,
  supports_treadmill_modality INTEGER NOT NULL DEFAULT 0, overrides_catalog INTEGER NOT NULL DEFAULT 0
);
", record_indexes!("cardio_activities"), "",
        "CREATE TABLE workouts (", record_columns!(), "  name TEXT NOT NULL CHECK (length(trim(name)) BETWEEN 1 AND 200),
  description TEXT, source_label TEXT, tags_json TEXT NOT NULL DEFAULT '[]',
  segments_json TEXT NOT NULL DEFAULT '[]'
);
", record_indexes!("workouts"), "",
        "CREATE TABLE programs (", record_columns!(), "  name TEXT NOT NULL, description TEXT, source_label TEXT,
  weekly_schedule_json TEXT NOT NULL DEFAULT '[]'
);
", record_indexes!("programs"), "",
        "CREATE TABLE program_marks (", record_columns!(), "  date TEXT NOT NULL, program_id TEXT NOT NULL, block_id TEXT NOT NULL,
  item TEXT NOT NULL,
  done INTEGER NOT NULL
);
", record_indexes!("program_marks"), "",
        "CREATE TABLE weight_routines (", record_columns!(), "  name TEXT NOT NULL, exercise_ids_json TEXT NOT NULL DEFAULT '[]', notes TEXT
);
", record_indexes!("weight_routines"), "",
        "CREATE TABLE cardio_routines (", record_columns!(), "  name TEXT NOT NULL, activity_json TEXT NOT NULL, modality TEXT NOT NULL, treadmill_json TEXT,
  target_duration_minutes INTEGER, steps_json TEXT NOT NULL DEFAULT '[]',
  repeat_days_json TEXT NOT NULL DEFAULT '[]', notes TEXT NOT NULL DEFAULT ''
);
", record_indexes!("cardio_routines"), "",
        "CREATE TABLE cardio_quick_launches (", record_columns!(), "  name TEXT NOT NULL, activity_json TEXT NOT NULL, modality TEXT NOT NULL, treadmill_json TEXT,
  timer_mode TEXT NOT NULL, count_down_minutes INTEGER, outdoor_pace_speed REAL,
  outdoor_pace_speed_unit TEXT, default_ruck_load_kg REAL
);
", record_indexes!("cardio_quick_launches"), "",
        "CREATE TABLE stretch_routines (", record_columns!(), "  name TEXT NOT NULL, stretch_ids_json TEXT NOT NULL DEFAULT '[]',
  hold_seconds_per_stretch INTEGER NOT NULL DEFAULT 30,
  hold_seconds_by_stretch_json TEXT NOT NULL DEFAULT '{}',
  gap_seconds INTEGER, settle_and_rest INTEGER NOT NULL DEFAULT 0
);
", record_indexes!("stretch_routines"), "",
        "CREATE TABLE workout_runs (", record_columns!(), "  date TEXT NOT NULL, workout_id TEXT NOT NULL, workout_name TEXT, display_ref TEXT NOT NULL,
  started_utc TEXT, finished_utc TEXT,
  workout_snapshot_json TEXT,
  heart_rate_json TEXT,
  share_detail INTEGER NOT NULL DEFAULT 0
);
", record_indexes!("workout_runs"), "",
        "CREATE TABLE weight_workouts (", record_columns!(), "  date TEXT NOT NULL,
  source TEXT NOT NULL CHECK (source IN ('LIVE', 'MANUAL', 'IMPORTED')),
  started_utc TEXT, finished_utc TEXT, duration_seconds INTEGER,
  routine_id TEXT, routine_name TEXT,
  entries_json TEXT NOT NULL DEFAULT '[]',
  estimated_kcal REAL, heart_rate_json TEXT,
  heart_rate_exercise_segments_json TEXT NOT NULL DEFAULT '[]',
  run_id TEXT, run_segment_id TEXT, run_item_id TEXT, unified_session_id TEXT, unified_block_id TEXT,
  share_detail INTEGER NOT NULL DEFAULT 0
);
", record_indexes!("weight_workouts"), "CREATE INDEX idx_weight_workouts_run ON weight_workouts (run_id) WHERE run_id IS NOT NULL;
",
        "CREATE TABLE cardio_sessions (", record_columns!(), "  date TEXT NOT NULL,
  activity_json TEXT NOT NULL,
  activity_label TEXT NOT NULL,
  modality TEXT NOT NULL, treadmill_json TEXT,
  source TEXT NOT NULL CHECK (source IN ('MANUAL', 'DURATION_TIMER', 'IMPORTED')),
  started_utc TEXT, ended_utc TEXT, logged_utc TEXT NOT NULL,
  duration_minutes INTEGER NOT NULL, distance_meters REAL, estimated_kcal REAL,
  elevation_gain_meters REAL, elevation_loss_meters REAL, ruck_load_kg REAL,
  routine_id TEXT, routine_name TEXT,
  segments_json TEXT NOT NULL DEFAULT '[]', splits_json TEXT NOT NULL DEFAULT '[]',
  erg_json TEXT, heart_rate_json TEXT, route_image_url TEXT,
  run_id TEXT, run_segment_id TEXT, run_item_id TEXT, unified_session_id TEXT, unified_block_id TEXT,
  share_detail INTEGER NOT NULL DEFAULT 0
);
", record_indexes!("cardio_sessions"), "CREATE INDEX idx_cardio_sessions_run ON cardio_sessions (run_id) WHERE run_id IS NOT NULL;
",
        "CREATE TABLE stretch_sessions (", record_columns!(), "  date TEXT NOT NULL, logged_utc TEXT NOT NULL, total_minutes INTEGER NOT NULL,
  routine_id TEXT, routine_name TEXT, stretch_ids_json TEXT NOT NULL DEFAULT '[]',
  run_id TEXT, run_segment_id TEXT, run_item_id TEXT, unified_session_id TEXT, unified_block_id TEXT
);
", record_indexes!("stretch_sessions"), "CREATE INDEX idx_stretch_sessions_run ON stretch_sessions (run_id) WHERE run_id IS NOT NULL;
",
        "CREATE TABLE unified_sessions (", record_columns!(), "  date TEXT NOT NULL, routine_id TEXT NOT NULL, routine_name TEXT NOT NULL, display_ref TEXT NOT NULL,
  started_utc TEXT NOT NULL, finished_utc TEXT, session_json TEXT NOT NULL, heart_rate_json TEXT
);
", record_indexes!("unified_sessions"), "",
        "CREATE TABLE unified_routines (", record_columns!(), "  name TEXT NOT NULL, routine_json TEXT NOT NULL
);
", record_indexes!("unified_routines"), "",
        "CREATE TABLE heat_cold_sessions (", record_columns!(), "  date TEXT NOT NULL, mode TEXT NOT NULL CHECK (mode IN ('SAUNA', 'COLD_PLUNGE')),
  duration_seconds INTEGER NOT NULL, temp_value REAL, temp_unit TEXT,
  logged_utc TEXT NOT NULL, contrast_id TEXT
);
", record_indexes!("heat_cold_sessions"), "",
        "CREATE TABLE light_devices (", record_columns!(), "  name TEXT NOT NULL, brand TEXT NOT NULL DEFAULT '', device_type TEXT NOT NULL,
  wavelengths TEXT NOT NULL DEFAULT '', power_output TEXT NOT NULL DEFAULT '',
  recommended_duration_minutes INTEGER, notes TEXT NOT NULL DEFAULT ''
);
", record_indexes!("light_devices"), "",
        "CREATE TABLE light_routines (", record_columns!(), "  name TEXT NOT NULL, time_of_day TEXT NOT NULL, duration_minutes INTEGER NOT NULL,
  device_id TEXT, repeat_days_json TEXT NOT NULL DEFAULT '[]', notes TEXT NOT NULL DEFAULT ''
);
", record_indexes!("light_routines"), "",
        "CREATE TABLE light_sessions (", record_columns!(), "  date TEXT NOT NULL, minutes INTEGER NOT NULL, device_id TEXT, device_name TEXT,
  routine_id TEXT, routine_name TEXT, logged_utc TEXT NOT NULL
);
", record_indexes!("light_sessions"), "",
        "CREATE TABLE supplements (", record_columns!(), "  name TEXT NOT NULL, brand TEXT NOT NULL DEFAULT '', dosage_plan_json TEXT NOT NULL DEFAULT '{}',
  notes TEXT NOT NULL DEFAULT '', product_id TEXT, info_json TEXT
);
", record_indexes!("supplements"), "",
        "CREATE TABLE supplement_routines (", record_columns!(), "  name TEXT NOT NULL, time_of_day TEXT NOT NULL, steps_json TEXT NOT NULL DEFAULT '[]',
  notes TEXT NOT NULL DEFAULT ''
);
", record_indexes!("supplement_routines"), "",
        "CREATE TABLE supplement_logs (", record_columns!(), "  date TEXT NOT NULL, kind TEXT NOT NULL CHECK (kind IN ('routine', 'single')),
  routine_id TEXT, routine_name TEXT, taken_utc TEXT, intakes_json TEXT NOT NULL
);
", record_indexes!("supplement_logs"), "",
        "CREATE TABLE fasts (", record_columns!(), "  kind TEXT NOT NULL CHECK (kind IN ('EXTENDED', 'INTERMITTENT')),
  status TEXT NOT NULL CHECK (status IN ('ACTIVE', 'COMPLETED', 'CANCELLED')),
  started_utc TEXT NOT NULL, target_end_utc TEXT NOT NULL, ended_utc TEXT,
  target_days INTEGER NOT NULL DEFAULT 0, target_hours INTEGER NOT NULL DEFAULT 0,
  fasting_hours INTEGER NOT NULL DEFAULT 0, eating_hours INTEGER NOT NULL DEFAULT 0,
  protocol_label TEXT NOT NULL DEFAULT '', mood TEXT, weight TEXT NOT NULL DEFAULT '',
  notes TEXT NOT NULL DEFAULT ''
);
", record_indexes!("fasts"), "CREATE UNIQUE INDEX idx_fasts_active ON fasts (household_id, owner_user_id)
  WHERE status = 'ACTIVE' AND deleted_utc IS NULL;
",
        "CREATE TABLE body_days (", record_columns!(), "  date TEXT NOT NULL, weight_kg REAL, measurements_cm_json TEXT NOT NULL DEFAULT '{}',
  note TEXT NOT NULL DEFAULT ''
);
", record_indexes!("body_days"), "CREATE UNIQUE INDEX idx_body_days_date ON body_days (household_id, owner_user_id, date)
  WHERE deleted_utc IS NULL;
",
        "CREATE TABLE reminders (", record_columns!(), "  routine_id TEXT NOT NULL, routine_name TEXT NOT NULL, enabled INTEGER NOT NULL,
  hour INTEGER NOT NULL CHECK (hour BETWEEN 0 AND 23), minute INTEGER NOT NULL CHECK (minute BETWEEN 0 AND 59),
  frequency TEXT NOT NULL, repeat_days_json TEXT NOT NULL DEFAULT '[]'
);
", record_indexes!("reminders"), "",
        "CREATE TABLE goals (", record_columns!(), "  title TEXT NOT NULL, metric_type TEXT NOT NULL, target INTEGER NOT NULL,
  cardio_filter TEXT NOT NULL DEFAULT 'any', selected INTEGER NOT NULL DEFAULT 1
);
", record_indexes!("goals"), "",
        "CREATE TABLE equipment (", record_columns!(), "  name TEXT NOT NULL, catalog_kind TEXT NOT NULL, modalities_json TEXT NOT NULL DEFAULT '[]',
  details_json TEXT NOT NULL DEFAULT '{}',
  show_in_cypherlog INTEGER NOT NULL DEFAULT 0
);
", record_indexes!("equipment"), "",
        "CREATE TABLE training_profiles (", record_columns!(), "  profile_json TEXT NOT NULL
);
", record_indexes!("training_profiles"), "CREATE UNIQUE INDEX idx_training_profiles_one ON training_profiles (household_id, owner_user_id)
  WHERE deleted_utc IS NULL;
",
        "CREATE TABLE standards (", record_columns!(), "  name TEXT NOT NULL, description TEXT NOT NULL DEFAULT '', source_json TEXT,
  events_json TEXT NOT NULL DEFAULT '[]'
);
", record_indexes!("standards"), "",
        "CREATE TABLE standard_results (", record_columns!(), "  date TEXT NOT NULL, standard_id TEXT NOT NULL, event_id TEXT NOT NULL, value REAL NOT NULL, note TEXT
);
", record_indexes!("standard_results"), "",
        "CREATE TABLE coach_reviews (", record_columns!(), "  kind TEXT NOT NULL CHECK (kind IN ('review', 'weekly')), week_start TEXT,
  period_label TEXT NOT NULL DEFAULT '', period_start TEXT, period_end TEXT,
  generated_utc TEXT NOT NULL, weight_unit TEXT, model TEXT, prompt_version TEXT,
  review_json TEXT NOT NULL, lift_targets_json TEXT NOT NULL DEFAULT '[]'
);
", record_indexes!("coach_reviews"), "",
        "CREATE TABLE weight_workout_exercises (
  workout_id TEXT NOT NULL REFERENCES weight_workouts(id) ON DELETE CASCADE,
  exercise_id TEXT NOT NULL, date TEXT NOT NULL,
  PRIMARY KEY (exercise_id, date, workout_id)
) WITHOUT ROWID;
CREATE INDEX idx_weight_workout_exercises_workout ON weight_workout_exercises (workout_id);
",
        "CREATE TABLE record_files (
  id             TEXT PRIMARY KEY,
  household_id   TEXT NOT NULL REFERENCES households(id) ON DELETE CASCADE,
  record_type    TEXT NOT NULL,
  record_id      TEXT NOT NULL,
  role           TEXT NOT NULL CHECK (role IN ('gps', 'heart_rate', 'photo')),
  app_id         TEXT,
  sha256         TEXT CHECK (length(sha256) = 64),
  content_sha256 TEXT CHECK (length(content_sha256) = 64),
  status         TEXT NOT NULL CHECK (status IN ('stored', 'missing')),
  bytes          INTEGER,
  item_count     INTEGER,
  first_utc      TEXT, last_utc TEXT, added_utc TEXT,
  preview_json   TEXT,
  position       INTEGER NOT NULL DEFAULT 0,
  created_utc    TEXT NOT NULL, created_by TEXT NOT NULL,
  CHECK ((status = 'stored') = (sha256 IS NOT NULL AND content_sha256 IS NOT NULL)),
  CHECK (status = 'stored' OR app_id IS NOT NULL)
);
CREATE INDEX idx_record_files_record ON record_files (record_id);
CREATE UNIQUE INDEX idx_record_files_once ON record_files (record_id, role, content_sha256);
CREATE UNIQUE INDEX idx_record_files_app_id ON record_files (record_id, role, app_id) WHERE app_id IS NOT NULL;
CREATE INDEX idx_record_files_sha ON record_files (sha256);
",
        "CREATE TABLE deleted_app_ids (
  household_id TEXT NOT NULL REFERENCES households(id) ON DELETE CASCADE,
  user_id TEXT NOT NULL REFERENCES users(id),
  record_type TEXT NOT NULL, app_id TEXT NOT NULL, deleted_utc TEXT NOT NULL,
  source TEXT NOT NULL CHECK (source IN ('server', 'phone_export', 'relay_export')),
  PRIMARY KEY (household_id, user_id, record_type, app_id)
) WITHOUT ROWID;
",
    ),
}, Migration {
    id: "erv_0002",
    sql: "CREATE TABLE import_runs (
  id             TEXT PRIMARY KEY,
  household_id   TEXT NOT NULL REFERENCES households(id) ON DELETE CASCADE,
  user_id        TEXT NOT NULL REFERENCES users(id),
  started_utc    TEXT NOT NULL,
  finished_utc   TEXT NOT NULL,
  dry_run        INTEGER NOT NULL,
  status         TEXT NOT NULL CHECK (status IN ('ok', 'refused')),
  phone_sha256   TEXT NOT NULL,
  relay_sha256   TEXT,
  phone_complete INTEGER NOT NULL,
  relay_complete INTEGER,
  report_json    TEXT NOT NULL
);
CREATE INDEX idx_import_runs_person ON import_runs (household_id, user_id, id);
CREATE TABLE import_items (
  household_id  TEXT NOT NULL REFERENCES households(id) ON DELETE CASCADE,
  user_id       TEXT NOT NULL REFERENCES users(id),
  source        TEXT NOT NULL CHECK (source IN ('phone', 'relay')),
  record_type   TEXT NOT NULL,
  app_id        TEXT NOT NULL,
  place         TEXT NOT NULL,
  entry_sha256  TEXT NOT NULL,
  outcome       TEXT NOT NULL,
  why           TEXT,
  target_id     TEXT,
  kept_json     TEXT,
  kept_sha256   TEXT,
  other_json    TEXT,
  first_run_id  TEXT NOT NULL REFERENCES import_runs(id),
  PRIMARY KEY (household_id, user_id, source, record_type, app_id)
);
CREATE INDEX idx_import_items_outcome ON import_items (household_id, user_id, outcome);
",
}, Migration {
    id: "erv_0003",
    sql: "CREATE TABLE agent_access (
  token_id   TEXT PRIMARY KEY REFERENCES auth_tokens(id) ON DELETE CASCADE,
  heart_rate INTEGER NOT NULL CHECK (heart_rate IN (0, 1))
);
CREATE TABLE coach_choices (
  user_id TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
  coach   TEXT NOT NULL CHECK (coach IN ('MAPLE', 'AGENT', 'OFF'))
);
",
}, Migration {
    id: "erv_0004",
    sql: "CREATE TABLE coach_requests (
  id                 TEXT PRIMARY KEY,
  household_id       TEXT NOT NULL REFERENCES households(id) ON DELETE CASCADE,
  user_id            TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  kind               TEXT NOT NULL CHECK (kind IN ('workout_edit', 'workout_create', 'plan_suggest', 'draft_feedback')),
  status             TEXT NOT NULL CHECK (status IN ('open', 'fulfilled', 'dismissed')),
  target_workout_id  TEXT,
  target_program_id  TEXT,
  target_draft_id    TEXT,
  prompt             TEXT NOT NULL CHECK (length(trim(prompt)) BETWEEN 1 AND 2000),
  chips_json         TEXT NOT NULL DEFAULT '[]',
  fulfilled_draft_id TEXT,
  fulfilled_by       TEXT,
  created_utc        TEXT NOT NULL,
  updated_utc        TEXT NOT NULL
);
CREATE INDEX idx_coach_requests_user ON coach_requests (household_id, user_id, status, created_utc DESC, id DESC);
",
}];
