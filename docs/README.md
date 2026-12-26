# ERV Documentation

This folder is organized by purpose so release-critical docs are easy to find and older planning notes do not crowd the main view.

## Roadmap (start here)

- **[Phased roadmap (short)](PHASES.md)** — Phase 1–4 status; safe to open in Cursor
- **Active specs:** `architecture/` (Start9 checklist, workout composer, planner merge)

> **Cursor freezes on large docs?** Use **`PHASES.md`** first. Archived reference material
> lives under **`archive/`**. See `architecture/START9_SCAFFOLD_AUDIT.md` for build/index
> freeze causes.

## Release

- [Android release signing](release/ANDROID_RELEASE_SIGNING.md)
- [GitHub releases and Obtainium](release/GITHUB_RELEASES_AND_OBTAINIUM.md)
- [Zapstore release checklist](release/ZAPSTORE_RELEASE_CHECKLIST.md)
- [Zapstore store listing draft](release/ZAPSTORE_STORE_LISTING.md)
- [Manual release test checklist](release/MANUAL_RELEASE_TEST_CHECKLIST.md)
- [Android permissions guide](release/ANDROID_PERMISSIONS.md)

## Policies

- [Privacy policy](policies/PRIVACY_POLICY.md)

## Import and reference

- [Data import/export overview](import/DATA_IMPORT_EXPORT.md)
- ["Export everything" formats, phone and relay](EXPORT_FORMAT.md)
- [Workout import schema](import/workouts_import_schema.md)
- [Programs import AI guide](import/programs_import_ai_guide.md)
- [Cardio import AI guide](import/cardio_training_import_ai_guide.md)
- [Cardio import CSV guide](import/cardio_training_import_csv_guide.md)
- [Cardio Nostr events reference](import/cardio_training_nostr_events_reference.md)
- [Weight import AI guide](import/weight_training_import_ai_guide.md)
- [Weight import CSV guide](import/weight_training_import_csv_guide.md)
- [Weight built-in exercise IDs](import/weight_training_builtin_exercise_ids.md)

## Architecture (active)

- [Phased roadmap (short)](PHASES.md) — **read this first**
- [Cypherpunk privacy checklist](architecture/CYPHERPUNK_PRIVACY_CHECKLIST.md) — prioritized privacy engineering (relay defaults, encryption, AI)
- [Start9 companion v1 checklist](architecture/START9_COMPANION_V1.md)
- [Workout plan editor spec](architecture/WORKOUT_PLAN_EDITOR_SPEC.md) (large — open as plain text if needed)
- [Programs + workouts merge](architecture/PROGRAMS_AND_WORKOUTS_MERGE_AND_AI.md)
- [My Day — unified health schedule](architecture/MY_DAY_HEALTH_SCHEDULE.md) (draft)
- [Athlete context & web prep (pre-AI)](architecture/ATHLETE_CONTEXT_WEB_PREP.md)
- [AI coach — Maple Proxy integration](architecture/AI_COACH_MAPLE_INTEGRATION.md) (Phase 4, web/Start9 only; milestones M0–M6)
- [Start9 scaffold audit](architecture/START9_SCAFFOLD_AUDIT.md) (Cursor freeze notes)
- [Workout schema examples](architecture/examples/README.md)

## Archive

- [Archive index](archive/README.md) — historical specs, vision docs, future plans
- [Plan of action](archive/PLAN_OF_ACTION.md) (whole-app Nostr reference, ~104 KB)
- [Weight training spec](archive/WEIGHT_TRAINING_SPEC.md) (shipped implementation diary)
- [Protocol graph](archive/vision/PROTOCOL_GRAPH.md) (Phase 4+ vision)
- [Planning archive](archive/planning/) (GPS, body tracker, etc.)
