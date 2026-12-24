package com.erv.app.fullexport

import com.erv.app.fullexport.JsonMetric.Collect
import com.erv.app.fullexport.JsonMetric.Count
import com.erv.app.fullexport.JsonMetric.Day
import com.erv.app.fullexport.JsonMetric.EpochSeconds
import com.erv.app.fullexport.JsonMetric.NonEmpty

/** What to count in each stored value, keyed by `store/key` (or the file name for app files). */
internal object ExportMetrics {
    const val GPS_TRACKS = "gps_tracks"
    const val GPS_POINTS = "gps_points"
    const val HR_RECORDS = "hr_records"
    const val HR_SAMPLES = "hr_samples"
    const val HR_WORKOUT_COPIES = "hr_whole_workout_copies"
    const val HR_WORKOUT_SAMPLES = "hr_whole_workout_samples"
    const val PHOTO_IDS = "photo_ids"

    /** Totals with their own place in the manifest, kept out of the per-type counts. */
    val totals = setOf(GPS_TRACKS, GPS_POINTS, HR_RECORDS, HR_SAMPLES, HR_WORKOUT_COPIES, HR_WORKOUT_SAMPLES)

    val workoutsInProgress = setOf("weight_workout_in_progress", "cardio_session_in_progress", "workout_run_in_progress", "unified_run_in_progress")

    private fun heartRate(record: String) = listOf(
        NonEmpty("$record.heartRate.samples", HR_RECORDS),
        Count("$record.heartRate.samples[]", HR_SAMPLES),
        // Every part of one composed workout carries the same whole-workout recording.
        NonEmpty("$record.workoutLink.sessionHeartRate.samples", HR_WORKOUT_COPIES),
        Count("$record.workoutLink.sessionHeartRate.samples[]", HR_WORKOUT_SAMPLES),
    )

    private fun logs(name: String, items: String, logs: String = "logs") =
        listOf(Count("$logs[].$items[]", name), Day("$logs[].date", name))

    val byKey: Map<String, List<JsonMetric>> = mapOf(
        "erv_weight_training/weight_training_state" to
            logs("weight_workouts", "workouts") + heartRate("logs[].workouts[]") +
            listOf(Count("exercises[]", "weight_exercises"), Count("routines[]", "weight_routines")),
        "erv_cardio/cardio_state" to
            logs("cardio_sessions", "sessions") + heartRate("logs[].sessions[]") + listOf(
                NonEmpty("logs[].sessions[].gpsTrack.points", GPS_TRACKS),
                Count("logs[].sessions[].gpsTrack.points[]", GPS_POINTS),
                Count("routines[]", "cardio_routines"),
                Count("quickLaunches[]", "cardio_quick_launches"),
                Count("customActivityTypes[]", "cardio_custom_activities"),
            ),
        "erv_workouts/workout_library_state" to listOf(
            Count("workouts[]", "workout_library"),
            Count("deletedWorkouts.*", "workout_delete_markers"),
            Count("activeRun", "workout_run_in_progress"),
        ),
        "erv_programs/programs_library_state" to listOf(
            Count("programs[]", "programs"),
            Count("completionState.*", "program_completions"),
            Count("checklistCompletion.*", "program_completions_old_format"),
        ),
        "erv_unified_routines/unified_routine_state" to listOf(
            Count("routines[]", "unified_routines"),
            Count("sessions[]", "unified_sessions"),
            EpochSeconds("sessions[].startedAtEpochSeconds", "unified_sessions"),
            Count("activeSession", "unified_run_in_progress"),
            NonEmpty("sessions[].heartRate.samples", HR_RECORDS),
            Count("sessions[].heartRate.samples[]", HR_SAMPLES),
        ),
        "erv_stretching/stretching_state" to
            logs("stretch_sessions", "sessions") + Count("routines[]", "stretch_routines") + listOf(
                NonEmpty("logs[].sessions[].workoutLink.sessionHeartRate.samples", HR_WORKOUT_COPIES),
                Count("logs[].sessions[].workoutLink.sessionHeartRate.samples[]", HR_WORKOUT_SAMPLES),
            ),
        "erv_heat_cold/heat_cold_state" to
            logs("sauna_sessions", "sessions", "saunaLogs") + logs("cold_plunge_sessions", "sessions", "coldLogs"),
        "erv_light_therapy/light_state" to logs("light_sessions", "sessions") +
            listOf(Count("devices[]", "light_devices"), Count("routines[]", "light_routines")),
        "erv_supplements/supplement_state" to
            logs("supplement_routine_runs", "routineRuns") + logs("supplement_single_intakes", "adHocIntakes") +
            listOf(Count("supplements[]", "supplements"), Count("routines[]", "supplement_routines")),
        "erv_fasting/active_session_json_v1" to listOf(Count("", "fast_in_progress")),
        "erv_fasting/history_json_v1" to
            listOf(Count("[]", "fasts"), EpochSeconds("[].startedAtEpochSeconds", "fasts")),
        "erv_fasting/deleted_sessions_json_v1" to listOf(Count("*", "fast_delete_markers")),
        "erv_body_tracker/body_tracker_state" to listOf(
            Count("logs[]", "body_tracker_days"),
            Day("logs[].date", "body_tracker_days"),
            Count("logs[].weightKg", "body_weights"),
            Count("logs[].photos[]", "body_photos"),
            Collect("logs[].photos[].id", PHOTO_IDS),
        ),
        "erv_routine_reminders/routine_reminder_state" to listOf(Count("reminders[]", "reminders")),
        "erv_prefs/goals_json_v1" to listOf(Count("[]", "goals")),
        "erv_prefs/owned_equipment_json_v1" to listOf(Count("[]", "equipment")),
        "erv_prefs/training_profile_json_v1" to listOf(Count("", "training_profile")),
        "erv_prefs/coach_review_json_v1" to listOf(Count("", "coach_review_latest")),
        "erv_prefs/coach_weekly_archive_json_v1" to listOf(Count("updates[]", "coach_weekly_reviews")),
        "erv_prefs/standard_results_json_v1" to
            listOf(Count("results[]", "standard_results"), Day("results[].date", "standard_results")),
        "erv_prefs/custom_standards_json_v1" to listOf(Count("standards[]", "custom_standards")),
        "erv_prefs/ble_saved_devices_json_v1" to listOf(Count("[]", "saved_sensors")),
        "erv_prefs/live_weight_workout_draft_json_v1" to listOf(Count("", "weight_workout_in_progress")),
        "erv_relay_publish_outbox/outbox_queue_v1" to emptyList(),
        "cardio_live_session.json" to listOf(Count("", "cardio_session_in_progress")),
        "media_library_manifest.json" to listOf(Count("items[]", "blossom_files_listed")),
    )
}
