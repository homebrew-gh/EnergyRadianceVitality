package com.erv.app.data

import com.erv.app.cardio.CardioDistanceUnit
import com.erv.app.standards.CustomStandardsPayload
import com.erv.app.standards.StandardResultsPayload
import com.erv.app.standards.decodeCustomStandards
import com.erv.app.standards.decodeStandardResults
import com.erv.app.hr.HeartRateZoneInputs
import com.erv.app.hr.HeartRateZoneMethod
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "erv_prefs")

enum class ThemeMode { LIGHT, DARK, SYSTEM }

enum class BodyWeightUnit {
    LB, KG
}

/** Stored by name in preferences and in heat/cold session JSON (`tempUnit`). */
@Serializable
enum class TemperatureUnit {
    FAHRENHEIT, CELSIUS
}

enum class CardioLiveSplitMode {
    OFF,
    MANUAL,
    AUTO
}

/** Between-set rest during live weight workout (timer next to workout clock). */
enum class WeightLiveRestTimerMode {
    OFF,
    /** Start the countdown when you check off a set. */
    AUTO,
    /** After you check off a set, tap Start next to the workout timer to begin the countdown. */
    MANUAL
}

/** Sounds for stretch holds (guided routines and stretches inside a workout). */
enum class StretchSoundStyle {
    /** Soft bell-like chimes (default). */
    SOFT_CHIME,

    /** Low, long singing bowl tones. */
    SINGING_BOWL,

    /** Short, dry wood block knocks. */
    WOOD_BLOCK,

    /** The original beeps, with the five-second countdown. */
    CLASSIC,

    /** No sound, gentle vibration only. */
    VIBRATE_ONLY,
}

/** How much the guided stretch voice says about each stretch. */
enum class StretchGuidanceDetail {
    /** Name and how-to for every stretch. */
    FULL,

    /** How-to only the first time a stretch comes up in a session; names after that. */
    FIRST_TIME,

    /** Names and sides only. */
    NAMES_ONLY,
}

/** Guided stretching “Next stretch” TTS voice; actual voices depend on the device TTS engine. */
enum class StretchGuidedTtsVoice {
    /** Follow the engine default for the current language. */
    SYSTEM_DEFAULT,

    /** Prefer a voice the engine labels as female, when available. */
    PREFER_FEMALE,

    /** Prefer a voice the engine labels as male, when available. */
    PREFER_MALE
}

/** How “Share Workout” uploads the route PNG when a media server URL is set. */
enum class WorkoutMediaUploadBackend {
    /** NIP-96 multipart + NIP-98 (kind 27235). */
    NIP96,

    /** Blossom PUT `/upload` + kind 24242 (e.g. Primal `blossom.primal.net`). */
    BLOSSOM
}

class UserPreferences(private val context: Context) {
    private val json = Json {
        ignoreUnknownKeys = true
    }

    private object Keys {
        val THEME = stringPreferencesKey("theme_mode")
        val BODY_WEIGHT_VALUE = stringPreferencesKey("body_weight_value")
        val BODY_WEIGHT_UNIT = stringPreferencesKey("body_weight_unit")
        val CARDIO_DISTANCE_UNIT = stringPreferencesKey("cardio_distance_unit")
        val WEIGHT_TRAINING_LOAD_UNIT = stringPreferencesKey("weight_training_load_unit")
        val SELECTED_GOAL_IDS = stringPreferencesKey("selected_goal_ids")
        val GOALS_JSON_V1 = stringPreferencesKey("goals_json_v1")
        val TEMPERATURE_UNIT = stringPreferencesKey("temperature_unit")
        val WORKOUT_BUBBLE_ENABLED = booleanPreferencesKey("workout_bubble_enabled")
        val CLASSIC_WELLNESS_TIMER = booleanPreferencesKey("classic_wellness_timer")
        val WEIGHT_LIVE_FGS_DISCLOSURE_SEEN = booleanPreferencesKey("weight_live_fgs_disclosure_seen")
        val CARDIO_GPS_RECORDING_PREFERRED = booleanPreferencesKey("cardio_gps_recording_preferred")
        val CARDIO_GPS_TRACK_RETAIN_ON_DEVICE = booleanPreferencesKey("cardio_gps_track_retain_on_device")
        val CARDIO_LIVE_SPLIT_MODE_V1 = stringPreferencesKey("cardio_live_split_mode_v1")
        val CARDIO_LIVE_AUTO_SPLIT_QUARTER_MILES_V1 = intPreferencesKey("cardio_live_auto_split_quarter_miles_v1")
        val NIP96_MEDIA_SERVER_ORIGIN = stringPreferencesKey("nip96_media_server_origin")
        val BLOSSOM_PUBLIC_SERVER_ORIGIN = stringPreferencesKey("blossom_public_server_origin")
        val BLOSSOM_PRIVATE_SERVER_ORIGIN = stringPreferencesKey("blossom_private_server_origin")
        val MEDIA_KEYS_SPLIT_V1 = booleanPreferencesKey("media_keys_split_v1")
        val ATTACH_ROUTE_IMAGE_WORKOUT_NOSTR = booleanPreferencesKey("attach_route_image_workout_nostr")
        val WORKOUT_MEDIA_UPLOAD_BACKEND = stringPreferencesKey("workout_media_upload_backend")
        val GYM_MEMBERSHIP = booleanPreferencesKey("gym_membership")
        val OWNED_EQUIPMENT_JSON_V1 = stringPreferencesKey("owned_equipment_json_v1")
        val TRAINING_PROFILE_JSON_V1 = stringPreferencesKey("training_profile_json_v1")
        val COACH_REVIEW_JSON_V1 = stringPreferencesKey("coach_review_json_v1")
        val COACH_WEEKLY_ARCHIVE_JSON_V1 = stringPreferencesKey("coach_weekly_archive_json_v1")
        /** generatedAt of the newest coach review the athlete has opened, for the Home "new" dot. */
        val COACH_SEEN_GENERATED_AT_V1 = longPreferencesKey("coach_seen_generated_at_v1")
        val STANDARD_RESULTS_JSON_V1 = stringPreferencesKey("standard_results_json_v1")
        val CUSTOM_STANDARDS_JSON_V1 = stringPreferencesKey("custom_standards_json_v1")
        val STANDARDS_HOME_CARD_HIDDEN_V1 = booleanPreferencesKey("standards_home_card_hidden_v1")
        val ENABLED_WEIGHT_EXERCISE_PACK_IDS_V1 = stringPreferencesKey("enabled_weight_exercise_pack_ids_v1")
        val LIVE_WEIGHT_WORKOUT_DRAFT_JSON_V1 = stringPreferencesKey("live_weight_workout_draft_json_v1")
        val LIVE_WEIGHT_WORKOUT_NOTIFICATION_SUPPRESSED_V1 =
            booleanPreferencesKey("live_weight_workout_notification_suppressed_v1")
        val STRETCH_GUIDED_TTS_VOICE = stringPreferencesKey("stretch_guided_tts_voice")
        val STRETCH_SOUND_STYLE = stringPreferencesKey("stretch_sound_style")
        val STRETCH_GUIDANCE_DETAIL = stringPreferencesKey("stretch_guidance_detail")
        /** MAC address of last paired BLE heart rate sensor (standard Heart Rate GATT service). */
        val BLE_HEART_RATE_DEVICE_ADDRESS = stringPreferencesKey("ble_heart_rate_device_address_v1")
        /** MAC address of preferred Cycling Speed and Cadence sensor for live cycling workouts. */
        val BLE_CSC_DEVICE_ADDRESS = stringPreferencesKey("ble_csc_device_address_v1")
        /** MAC address of preferred Concept2 PM erg monitor (proprietary BLE protocol). */
        val BLE_CONCEPT2_DEVICE_ADDRESS = stringPreferencesKey("ble_concept2_device_address_v1")
        /** MAC address of preferred FTMS smart trainer or treadmill (Fitness Machine Service). */
        val BLE_FTMS_DEVICE_ADDRESS = stringPreferencesKey("ble_ftms_device_address_v1")
        /** Saved BLE devices list for quick reconnects from Settings. */
        val BLE_SAVED_DEVICES_JSON_V1 = stringPreferencesKey("ble_saved_devices_json_v1")
        /** Wheel circumference used to convert CSC wheel revolutions into distance and speed. */
        val CYCLING_WHEEL_CIRCUMFERENCE_MM = intPreferencesKey("cycling_wheel_circumference_mm_v1")
        /** Optional max HR (bpm) for heart rate zone breakdown; empty = use workout peak as proxy. */
        val HEART_RATE_MAX_BPM = stringPreferencesKey("heart_rate_max_bpm_v1")
        val HEART_RATE_AGE_YEARS = stringPreferencesKey("heart_rate_age_years_v1")
        val HEART_RATE_RESTING_BPM = stringPreferencesKey("heart_rate_resting_bpm_v1")
        val HEART_RATE_ZONE_METHOD = stringPreferencesKey("heart_rate_zone_method_v1")
        /** Global BLE heart-rate strip above navigation; cardio screens hide it regardless. */
        val HEART_RATE_BANNER_EXPANDED = booleanPreferencesKey("heart_rate_banner_expanded_v1")
        /** User chose to use the app without creating a Nostr identity yet (local-only shell). */
        val USE_APP_WITHOUT_NOSTR_ACCOUNT_V1 = booleanPreferencesKey("use_app_without_nostr_account_v1")
        /** First-run setup / onboarding has been skipped or completed on this device. */
        val FIRST_RUN_SETUP_COMPLETED_V1 = booleanPreferencesKey("first_run_setup_completed_v1")
        /** Tracks whether this device has ever had a Nostr-backed ERV session. */
        val HAS_USED_NOSTR_IDENTITY_V1 = booleanPreferencesKey("has_used_nostr_identity_v1")
        /** Last known data relay URLs while signed in, used for later cleanup guidance. */
        val LAST_KNOWN_DATA_RELAYS_JSON_V1 = stringPreferencesKey("last_known_data_relays_json_v1")
        /** One-shot: dashboard Programs tile → Start stretch; consumed when Stretching opens. */
        val PROGRAM_DASHBOARD_STRETCH_LAUNCH_JSON_V1 = stringPreferencesKey("program_dashboard_stretch_launch_json_v1")
        /** One-shot: dashboard Programs tile → Start sauna/cold; consumed when Hot + Cold opens. */
        val PROGRAM_DASHBOARD_HEAT_COLD_LAUNCH_JSON_V1 = stringPreferencesKey("program_dashboard_heat_cold_launch_json_v1")
        /** One-shot: dashboard Programs tile → Start unified workout; consumed when Unified Workouts opens. */
        val PROGRAM_DASHBOARD_UNIFIED_ROUTINE_LAUNCH_JSON_V1 =
            stringPreferencesKey("program_dashboard_unified_routine_launch_json_v1")
        val WEIGHT_LIVE_REST_TIMER_MODE = stringPreferencesKey("weight_live_rest_timer_mode_v1")
        val WORKOUT_SESSION_REST_TIMER_MODE = stringPreferencesKey("workout_session_rest_timer_mode_v1")
        val WORKOUT_SESSION_RPE_LOGS_SET = booleanPreferencesKey("workout_session_rpe_logs_set_v1")
        val WORKOUT_SESSION_CARDIO_CUES = booleanPreferencesKey("workout_session_cardio_cues_v1")
        val WEIGHT_LIVE_REST_TIMER_SECONDS = intPreferencesKey("weight_live_rest_timer_seconds_v1")
        val WEIGHT_LIVE_REST_TIMER_COUNTDOWN_SOUND_ENABLED =
            booleanPreferencesKey("weight_live_rest_timer_countdown_sound_enabled_v1")
        val WEIGHT_LIVE_REST_TIMER_END_SOUND_ENABLED =
            booleanPreferencesKey("weight_live_rest_timer_end_sound_enabled_v1")
        /** Shown in Identity when using ERV without a Nostr key; not published to relays. */
        val LOCAL_PROFILE_DISPLAY_NAME_V1 = stringPreferencesKey("local_profile_display_name_v1")
        val LOCAL_PROFILE_PICTURE_URL_V1 = stringPreferencesKey("local_profile_picture_url_v1")
        val LOCAL_PROFILE_BIO_V1 = stringPreferencesKey("local_profile_bio_v1")
        val LAUNCH_PAD_TILE_ORDER_JSON_V1 = stringPreferencesKey("launch_pad_tile_order_json_v1")
        val LAUNCH_PAD_HIDDEN_TILES_JSON_V1 = stringPreferencesKey("launch_pad_hidden_tiles_json_v1")
        /**
         * When true (default), ERV does not publish NIP-65 kind 10002 relay list metadata.
         */
        val NEVER_PUBLISH_NIP65_RELAY_LIST_V1 = booleanPreferencesKey("never_publish_nip65_relay_list_v1")
        /**
         * Trust self-signed TLS for wss/https relay and media URLs (Start9, WireGuard, LAN).
         */
        val TRUST_SELF_SIGNED_LAN_TLS_V1 = booleanPreferencesKey("trust_self_signed_lan_tls_v1")
        val PLATE_BAR_BY_EXERCISE = stringPreferencesKey("plate_calculator_bar_by_exercise_v1")
    }

    val themeMode: Flow<ThemeMode> = context.dataStore.data.map { prefs ->
        when (prefs[Keys.THEME]) {
            "LIGHT" -> ThemeMode.LIGHT
            "DARK" -> ThemeMode.DARK
            else -> ThemeMode.SYSTEM
        }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.dataStore.edit { prefs ->
            prefs[Keys.THEME] = mode.name
        }
    }

    /** For MET-based cardio calorie estimate; null if unset. */
    val fallbackBodyWeightKg: Flow<Double?> = context.dataStore.data.map { prefs ->
        parseWeightKg(prefs[Keys.BODY_WEIGHT_VALUE], prefs[Keys.BODY_WEIGHT_UNIT])
    }

    val bodyWeightValue: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[Keys.BODY_WEIGHT_VALUE].orEmpty()
    }

    val bodyWeightUnit: Flow<BodyWeightUnit> = context.dataStore.data.map { prefs ->
        when (prefs[Keys.BODY_WEIGHT_UNIT]) {
            "KG" -> BodyWeightUnit.KG
            else -> BodyWeightUnit.LB
        }
    }

    suspend fun setFallbackBodyWeight(rawValue: String, unit: BodyWeightUnit) {
        context.dataStore.edit { prefs ->
            prefs[Keys.BODY_WEIGHT_VALUE] = rawValue.trim()
            prefs[Keys.BODY_WEIGHT_UNIT] = unit.name
        }
    }

    /** Cardio log / summaries / distance fields; default miles (and feet for elevation labels). */
    val cardioDistanceUnit: Flow<CardioDistanceUnit> = context.dataStore.data.map { prefs ->
        when (prefs[Keys.CARDIO_DISTANCE_UNIT]?.uppercase()) {
            "KILOMETERS", "KM" -> CardioDistanceUnit.KILOMETERS
            else -> CardioDistanceUnit.MILES
        }
    }

    suspend fun setCardioDistanceUnit(unit: CardioDistanceUnit) {
        context.dataStore.edit { prefs ->
            prefs[Keys.CARDIO_DISTANCE_UNIT] = when (unit) {
                CardioDistanceUnit.KILOMETERS -> "KM"
                CardioDistanceUnit.MILES -> "MILES"
            }
        }
    }

    /** Writes miles if no cardio distance key exists yet (first launch). Does not change km/mi if already set. */
    suspend fun ensureCardioDistanceDefaultMiles() {
        context.dataStore.edit { prefs ->
            if (prefs[Keys.CARDIO_DISTANCE_UNIT] == null) {
                prefs[Keys.CARDIO_DISTANCE_UNIT] = "MILES"
            }
        }
    }

    /**
     * One-time migration: older builds stored the Blossom base URL in [nip96MediaServerOrigin].
     * Copies that value into [blossomPublicServerOrigin] when upload backend is Blossom and public is still empty.
     */
    suspend fun ensureMediaKeysSplitV1() {
        context.dataStore.edit { prefs ->
            if (prefs[Keys.MEDIA_KEYS_SPLIT_V1] == true) return@edit
            val legacy = prefs[Keys.NIP96_MEDIA_SERVER_ORIGIN]?.trim().orEmpty()
            val backend = prefs[Keys.WORKOUT_MEDIA_UPLOAD_BACKEND]?.uppercase()
            if (legacy.isNotEmpty() && backend == WorkoutMediaUploadBackend.BLOSSOM.name) {
                if (prefs[Keys.BLOSSOM_PUBLIC_SERVER_ORIGIN].isNullOrBlank()) {
                    prefs[Keys.BLOSSOM_PUBLIC_SERVER_ORIGIN] = legacy
                }
            }
            prefs[Keys.MEDIA_KEYS_SPLIT_V1] = true
        }
    }

    /** Bar/load when logging weight-training sets (stored on disk as kg). Default lb when unset. */
    val weightTrainingLoadUnit: Flow<BodyWeightUnit> = context.dataStore.data.map { prefs ->
        when (prefs[Keys.WEIGHT_TRAINING_LOAD_UNIT]) {
            "KG" -> BodyWeightUnit.KG
            else -> BodyWeightUnit.LB
        }
    }

    suspend fun setWeightTrainingLoadUnit(unit: BodyWeightUnit) {
        context.dataStore.edit { prefs ->
            prefs[Keys.WEIGHT_TRAINING_LOAD_UNIT] = unit.name
        }
    }

    private val plateBarMapSerializer = MapSerializer(String.serializer(), String.serializer())

    private fun decodePlateBarMap(raw: String?): Map<String, String> =
        if (raw.isNullOrBlank()) {
            emptyMap()
        } else {
            runCatching { json.decodeFromString(plateBarMapSerializer, raw) }.getOrDefault(emptyMap())
        }

    /** Bar last picked in the plate calculator, by exercise id. Kept on this phone only. */
    val plateBarByExercise: Flow<Map<String, String>> = context.dataStore.data.map { prefs ->
        decodePlateBarMap(prefs[Keys.PLATE_BAR_BY_EXERCISE])
    }

    suspend fun setPlateBarForExercise(exerciseId: String, barId: String) {
        context.dataStore.edit { prefs ->
            val updated = decodePlateBarMap(prefs[Keys.PLATE_BAR_BY_EXERCISE]) + (exerciseId to barId)
            prefs[Keys.PLATE_BAR_BY_EXERCISE] = json.encodeToString(plateBarMapSerializer, updated)
        }
    }

    val temperatureUnit: Flow<TemperatureUnit> = context.dataStore.data.map { prefs ->
        when (prefs[Keys.TEMPERATURE_UNIT]) {
            "CELSIUS" -> TemperatureUnit.CELSIUS
            else -> TemperatureUnit.FAHRENHEIT
        }
    }

    suspend fun setTemperatureUnit(unit: TemperatureUnit) {
        context.dataStore.edit { prefs ->
            prefs[Keys.TEMPERATURE_UNIT] = unit.name
        }
    }

    /**
     * Legacy fixed-goal selection kept for one-version migration into [goals].
     * New writes should use [setGoals].
     */
    val selectedGoalIds: Flow<Set<String>> = context.dataStore.data.map { prefs ->
        parseGoalIdsFromStorage(prefs[Keys.SELECTED_GOAL_IDS])
    }

    suspend fun setSelectedGoalIds(ids: Set<String>) {
        context.dataStore.edit { prefs ->
            prefs[Keys.SELECTED_GOAL_IDS] = encodeGoalIdsForStorage(ids)
        }
    }

    /** User-authored weekly goals; migrates legacy goal ids on first read if needed. */
    val goals: Flow<List<UserGoalDefinition>> = context.dataStore.data.map { prefs ->
        decodeGoals(
            goalsJson = prefs[Keys.GOALS_JSON_V1],
            legacyGoalIds = prefs[Keys.SELECTED_GOAL_IDS],
        )
    }

    suspend fun setGoals(goals: List<UserGoalDefinition>) {
        context.dataStore.edit { prefs ->
            prefs[Keys.GOALS_JSON_V1] = json.encodeToString(ListSerializer(UserGoalDefinition.serializer()), goals)
            prefs[Keys.SELECTED_GOAL_IDS] = ""
        }
    }

    private fun decodeGoals(
        goalsJson: String?,
        legacyGoalIds: String?,
    ): List<UserGoalDefinition> {
        if (!goalsJson.isNullOrBlank()) {
            return runCatching {
                json.decodeFromString(ListSerializer(UserGoalDefinition.serializer()), goalsJson)
                    .map { goal ->
                        goal.copy(
                            title = goal.title.trim(),
                            target = goal.target.coerceAtLeast(1),
                        )
                    }
                    .filter { it.title.isNotBlank() }
            }.getOrDefault(emptyList())
        }
        return migrateLegacyGoalIds(parseGoalIdsFromStorage(legacyGoalIds))
    }

    /**
     * When true (default), live weight workout notifications may show a bubble on API 30+.
     * Ongoing notification remains whenever a live workout is active.
     */
    val workoutBubbleEnabled: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.WORKOUT_BUBBLE_ENABLED] ?: true
    }

    suspend fun setWorkoutBubbleEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.WORKOUT_BUBBLE_ENABLED] = enabled
        }
    }

    /**
     * Sauna, cold plunge and light therapy use the old in-screen timers instead of the background
     * wellness timer. Kept for a side-by-side check until the old timers are retired.
     */
    val classicWellnessTimer: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.CLASSIC_WELLNESS_TIMER] ?: false
    }

    suspend fun setClassicWellnessTimer(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.CLASSIC_WELLNESS_TIMER] = enabled
        }
    }

    /** User has acknowledged the foreground-service / notification disclosure for live weight workouts. */
    val weightLiveWorkoutFgsDisclosureSeen: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.WEIGHT_LIVE_FGS_DISCLOSURE_SEEN] == true
    }

    suspend fun setWeightLiveWorkoutFgsDisclosureSeen(seen: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.WEIGHT_LIVE_FGS_DISCLOSURE_SEEN] = seen
        }
    }

    /**
     * The rest timer mode the athlete picked, or `null` when they never chose one. The live screen
     * then counts down automatically wherever the workout prescribes a rest.
     */
    val weightLiveRestTimerModeChosen: Flow<WeightLiveRestTimerMode?> = context.dataStore.data.map { prefs ->
        when (prefs[Keys.WEIGHT_LIVE_REST_TIMER_MODE]?.uppercase()) {
            "AUTO" -> WeightLiveRestTimerMode.AUTO
            "MANUAL" -> WeightLiveRestTimerMode.MANUAL
            "OFF" -> WeightLiveRestTimerMode.OFF
            else -> null
        }
    }

    val weightLiveRestTimerMode: Flow<WeightLiveRestTimerMode> = context.dataStore.data.map { prefs ->
        when (prefs[Keys.WEIGHT_LIVE_REST_TIMER_MODE]?.uppercase()) {
            "AUTO" -> WeightLiveRestTimerMode.AUTO
            "MANUAL" -> WeightLiveRestTimerMode.MANUAL
            else -> WeightLiveRestTimerMode.OFF
        }
    }

    val weightLiveRestTimerSeconds: Flow<Int> = context.dataStore.data.map { prefs ->
        (prefs[Keys.WEIGHT_LIVE_REST_TIMER_SECONDS] ?: 90).coerceIn(10, 600)
    }

    val weightLiveRestTimerCountdownSoundEnabled: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.WEIGHT_LIVE_REST_TIMER_COUNTDOWN_SOUND_ENABLED] ?: true
    }

    val weightLiveRestTimerEndSoundEnabled: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.WEIGHT_LIVE_REST_TIMER_END_SOUND_ENABLED] ?: true
    }

    /**
     * The workout session screen's rest timer setting. Kept apart from the weight screen's, so
     * a setting picked there never takes away the rests of a workout; Auto until changed.
     */
    val workoutSessionRestTimerMode: Flow<WeightLiveRestTimerMode> = context.dataStore.data.map { prefs ->
        when (prefs[Keys.WORKOUT_SESSION_REST_TIMER_MODE]?.uppercase()) {
            "OFF" -> WeightLiveRestTimerMode.OFF
            "MANUAL" -> WeightLiveRestTimerMode.MANUAL
            else -> WeightLiveRestTimerMode.AUTO
        }
    }

    /**
     * Session screen: picking an RPE chip logs the set and starts its rest. Off brings back the
     * check button, for logging (and starting the rest) by hand. On until changed.
     */
    val workoutSessionRpeLogsSet: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.WORKOUT_SESSION_RPE_LOGS_SET] ?: true
    }

    suspend fun setWorkoutSessionRpeLogsSet(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.WORKOUT_SESSION_RPE_LOGS_SET] = enabled
        }
    }

    /** Spoken and vibration cues on session cardio legs: splits, laps, legs, the last seconds. */
    val workoutSessionCardioCues: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.WORKOUT_SESSION_CARDIO_CUES] ?: true
    }

    suspend fun setWorkoutSessionCardioCues(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.WORKOUT_SESSION_CARDIO_CUES] = enabled
        }
    }

    suspend fun setWorkoutSessionRestTimerMode(mode: WeightLiveRestTimerMode) {
        context.dataStore.edit { prefs ->
            prefs[Keys.WORKOUT_SESSION_REST_TIMER_MODE] = mode.name
        }
    }

    suspend fun setWeightLiveRestTimerMode(mode: WeightLiveRestTimerMode) {
        context.dataStore.edit { prefs ->
            prefs[Keys.WEIGHT_LIVE_REST_TIMER_MODE] = mode.name
        }
    }

    suspend fun setWeightLiveRestTimerSeconds(seconds: Int) {
        context.dataStore.edit { prefs ->
            prefs[Keys.WEIGHT_LIVE_REST_TIMER_SECONDS] = seconds.coerceIn(10, 600)
        }
    }

    suspend fun setWeightLiveRestTimerCountdownSoundEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.WEIGHT_LIVE_REST_TIMER_COUNTDOWN_SOUND_ENABLED] = enabled
        }
    }

    suspend fun setWeightLiveRestTimerEndSoundEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.WEIGHT_LIVE_REST_TIMER_END_SOUND_ENABLED] = enabled
        }
    }

    /**
     * When true (default), supported outdoor timer sessions such as walk / run / hike / ruck / cycling
     * may record GPS if the user grants location permission. Does not affect manual logs or indoor
     * (treadmill) activities.
     */
    val cardioGpsRecordingPreferred: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.CARDIO_GPS_RECORDING_PREFERRED] ?: true
    }

    suspend fun setCardioGpsRecordingPreferred(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.CARDIO_GPS_RECORDING_PREFERRED] = enabled
        }
    }

    /**
     * When true (default), completed sessions may persist [com.erv.app.cardio.CardioSession.gpsTrack] locally.
     * When false, point lists are not stored after save (summaries and optional route image URL still can be).
     */
    val cardioGpsTrackRetainOnDevice: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.CARDIO_GPS_TRACK_RETAIN_ON_DEVICE] ?: true
    }

    suspend fun setCardioGpsTrackRetainOnDevice(retain: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.CARDIO_GPS_TRACK_RETAIN_ON_DEVICE] = retain
        }
    }

    /** GPS-only live workout split behavior; default off until the user opts in. */
    val cardioLiveSplitMode: Flow<CardioLiveSplitMode> = context.dataStore.data.map { prefs ->
        when (prefs[Keys.CARDIO_LIVE_SPLIT_MODE_V1]?.uppercase()) {
            "MANUAL" -> CardioLiveSplitMode.MANUAL
            "AUTO" -> CardioLiveSplitMode.AUTO
            else -> CardioLiveSplitMode.OFF
        }
    }

    suspend fun setCardioLiveSplitMode(mode: CardioLiveSplitMode) {
        context.dataStore.edit { prefs ->
            prefs[Keys.CARDIO_LIVE_SPLIT_MODE_V1] = mode.name
        }
    }

    /** Stored as quarter-mile units: 1 = 0.25 mi, 4 = 1.0 mi, 12 = 3.0 mi. */
    val cardioLiveAutoSplitQuarterMiles: Flow<Int> = context.dataStore.data.map { prefs ->
        (prefs[Keys.CARDIO_LIVE_AUTO_SPLIT_QUARTER_MILES_V1] ?: 4).coerceIn(1, 12)
    }

    suspend fun setCardioLiveAutoSplitQuarterMiles(quarterMiles: Int) {
        context.dataStore.edit { prefs ->
            prefs[Keys.CARDIO_LIVE_AUTO_SPLIT_QUARTER_MILES_V1] = quarterMiles.coerceIn(1, 12)
        }
    }

    val workoutMediaUploadBackend: Flow<WorkoutMediaUploadBackend> = context.dataStore.data.map { prefs ->
        when (prefs[Keys.WORKOUT_MEDIA_UPLOAD_BACKEND]?.uppercase()) {
            "BLOSSOM" -> WorkoutMediaUploadBackend.BLOSSOM
            else -> WorkoutMediaUploadBackend.NIP96
        }
    }

    suspend fun setWorkoutMediaUploadBackend(backend: WorkoutMediaUploadBackend) {
        context.dataStore.edit { prefs ->
            prefs[Keys.WORKOUT_MEDIA_UPLOAD_BACKEND] = backend.name
        }
    }

    /** HTTPS origin for NIP-96 only (`/.well-known/nostr/nip96.json`). */
    val nip96MediaServerOrigin: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[Keys.NIP96_MEDIA_SERVER_ORIGIN].orEmpty()
    }

    suspend fun setNip96MediaServerOrigin(origin: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.NIP96_MEDIA_SERVER_ORIGIN] = origin.trim()
        }
    }

    /**
     * Public Blossom base URL (`PUT …/upload`). Used for workout route images linked from kind 1 notes.
     * Not for sensitive media — use [blossomPrivateServerOrigin] for that.
     */
    val blossomPublicServerOrigin: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[Keys.BLOSSOM_PUBLIC_SERVER_ORIGIN].orEmpty()
    }

    suspend fun setBlossomPublicServerOrigin(origin: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.BLOSSOM_PUBLIC_SERVER_ORIGIN] = origin.trim()
        }
    }

    /**
     * Private Blossom base URL for personal media (e.g. future body-progress photos). ERV does not use this
     * for Nostr posts or kind 1 content.
     */
    val blossomPrivateServerOrigin: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[Keys.BLOSSOM_PRIVATE_SERVER_ORIGIN].orEmpty()
    }

    suspend fun setBlossomPrivateServerOrigin(origin: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.BLOSSOM_PRIVATE_SERVER_ORIGIN] = origin.trim()
        }
    }

    /** One-shot read for post-login import of **public** Blossom (kind 10063). */
    suspend fun peekBlossomPublicServerOrigin(): String =
        context.dataStore.data.map { prefs -> prefs[Keys.BLOSSOM_PUBLIC_SERVER_ORIGIN].orEmpty() }.first()

    /**
     * When true, “Share Workout” uploads the watermarked route PNG (if GPS was recorded) and adds
     * [imeta] + URL to the kind 1 note. Default off — enable in Settings when you want image links.
     */
    val attachRouteImageToWorkoutNostrShare: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.ATTACH_ROUTE_IMAGE_WORKOUT_NOSTR] ?: false
    }

    suspend fun setAttachRouteImageToWorkoutNostrShare(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.ATTACH_ROUTE_IMAGE_WORKOUT_NOSTR] = enabled
        }
    }

    /**
     * When true (default), ERV does not publish NIP-65 relay list metadata (kind 10002), so relay URLs are not
     * advertised on the network. Turn off only if you want other Nostr clients to discover your relay set.
     */
    val neverPublishNip65RelayList: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.NEVER_PUBLISH_NIP65_RELAY_LIST_V1] ?: true
    }

    suspend fun setNeverPublishNip65RelayList(neverPublish: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.NEVER_PUBLISH_NIP65_RELAY_LIST_V1] = neverPublish
        }
    }

    val trustSelfSignedLanTls: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.TRUST_SELF_SIGNED_LAN_TLS_V1] ?: false
    }

    suspend fun setTrustSelfSignedLanTls(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.TRUST_SELF_SIGNED_LAN_TLS_V1] = enabled
        }
    }

    suspend fun peekTrustSelfSignedLanTls(): Boolean =
        context.dataStore.data.map { prefs -> prefs[Keys.TRUST_SELF_SIGNED_LAN_TLS_V1] ?: false }.first()

    /** Commercial or other gym access; useful for AI / workout planning. */
    val gymMembership: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.GYM_MEMBERSHIP] == true
    }

    suspend fun setGymMembership(member: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.GYM_MEMBERSHIP] = member
        }
    }

    /** Equipment the user owns at home (or elsewhere), tagged by modality. */
    val ownedEquipment: Flow<List<OwnedEquipmentItem>> = context.dataStore.data.map { prefs ->
        decodeOwnedEquipmentList(prefs[Keys.OWNED_EQUIPMENT_JSON_V1])
    }

    suspend fun setOwnedEquipment(items: List<OwnedEquipmentItem>) {
        context.dataStore.edit { prefs ->
            prefs[Keys.OWNED_EQUIPMENT_JSON_V1] = encodeOwnedEquipmentList(items)
        }
    }

    val trainingProfile: Flow<TrainingProfileNostrPayload> = context.dataStore.data.map { prefs ->
        decodeTrainingProfile(prefs[Keys.TRAINING_PROFILE_JSON_V1])
    }

    suspend fun setTrainingProfile(profile: TrainingProfileNostrPayload) {
        context.dataStore.edit { prefs ->
            val encoded = encodeTrainingProfile(profile)
            if (profile.isBlank()) {
                prefs.remove(Keys.TRAINING_PROFILE_JSON_V1)
            } else {
                prefs[Keys.TRAINING_PROFILE_JSON_V1] = encoded
            }
        }
    }

    /** Latest AI coach review from the web companion (`erv/coach/review`), or null. */
    val coachReview: Flow<CoachReviewSyncPayload?> = context.dataStore.data.map { prefs ->
        decodeCoachReview(prefs[Keys.COACH_REVIEW_JSON_V1])
    }

    /** Keeps [payload] unless the stored review is newer. */
    suspend fun setCoachReviewIfNewer(payload: CoachReviewSyncPayload) {
        context.dataStore.edit { prefs ->
            val current = decodeCoachReview(prefs[Keys.COACH_REVIEW_JSON_V1])
            if (current == null || payload.generatedAtEpochSeconds >= current.generatedAtEpochSeconds) {
                prefs[Keys.COACH_REVIEW_JSON_V1] = encodeCoachReview(payload)
            }
        }
    }

    /** Weekly coach updates from the web (`erv/coach/review/week/<Monday>`), newest week first. */
    val coachWeeklyUpdates: Flow<List<CoachReviewSyncPayload>> = context.dataStore.data.map { prefs ->
        decodeCoachWeeklyArchive(prefs[Keys.COACH_WEEKLY_ARCHIVE_JSON_V1]).updates
    }

    /** Adds weekly updates read from the relay; older copies of the same week are replaced. */
    suspend fun mergeCoachWeeklyUpdates(incoming: List<CoachReviewSyncPayload>) {
        if (incoming.isEmpty()) return
        context.dataStore.edit { prefs ->
            val current = decodeCoachWeeklyArchive(prefs[Keys.COACH_WEEKLY_ARCHIVE_JSON_V1]).updates
            val merged = mergeCoachWeeklyUpdates(current, incoming)
            if (merged != current) {
                prefs[Keys.COACH_WEEKLY_ARCHIVE_JSON_V1] = encodeCoachWeeklyArchive(CoachWeeklyArchive(merged))
            }
        }
    }

    val coachSeenGeneratedAt: Flow<Long> = context.dataStore.data.map { prefs ->
        prefs[Keys.COACH_SEEN_GENERATED_AT_V1] ?: 0L
    }

    suspend fun markCoachSeen(generatedAtEpochSeconds: Long) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.COACH_SEEN_GENERATED_AT_V1] ?: 0L
            if (generatedAtEpochSeconds > current) prefs[Keys.COACH_SEEN_GENERATED_AT_V1] = generatedAtEpochSeconds
        }
    }

    /** Fitness standard test results logged on the web (`erv/standards/results`). */
    val standardResults: Flow<StandardResultsPayload> = context.dataStore.data.map { prefs ->
        decodeStandardResults(prefs[Keys.STANDARD_RESULTS_JSON_V1]) ?: StandardResultsPayload()
    }

    /** Keeps [raw] unless the stored results are newer. */
    suspend fun setStandardResultsIfNewer(raw: String) {
        val incoming = decodeStandardResults(raw) ?: return
        context.dataStore.edit { prefs ->
            val current = decodeStandardResults(prefs[Keys.STANDARD_RESULTS_JSON_V1])
            if (current == null || incoming.lastModifiedEpochSeconds >= current.lastModifiedEpochSeconds) {
                prefs[Keys.STANDARD_RESULTS_JSON_V1] = raw
            }
        }
    }

    /** Custom fitness standards built on the web (`erv/standards/custom`). */
    val customStandards: Flow<CustomStandardsPayload> = context.dataStore.data.map { prefs ->
        decodeCustomStandards(prefs[Keys.CUSTOM_STANDARDS_JSON_V1]) ?: CustomStandardsPayload()
    }

    /** Keeps [raw] unless the stored custom standards are newer. */
    suspend fun setCustomStandardsIfNewer(raw: String) {
        val incoming = decodeCustomStandards(raw) ?: return
        context.dataStore.edit { prefs ->
            val current = decodeCustomStandards(prefs[Keys.CUSTOM_STANDARDS_JSON_V1])
            if (current == null || incoming.lastModifiedEpochSeconds >= current.lastModifiedEpochSeconds) {
                prefs[Keys.CUSTOM_STANDARDS_JSON_V1] = raw
            }
        }
    }

    /** True when the user hid the Standards card on Home. */
    val standardsHomeCardHidden: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.STANDARDS_HOME_CARD_HIDDEN_V1] ?: false
    }

    suspend fun setStandardsHomeCardHidden(hidden: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.STANDARDS_HOME_CARD_HIDDEN_V1] = hidden }
    }

    /** Specialty exercise packs that should be visible in library pickers. */
    val enabledWeightExercisePackIds: Flow<Set<String>> = context.dataStore.data.map { prefs ->
        decodeDelimitedIdSet(prefs[Keys.ENABLED_WEIGHT_EXERCISE_PACK_IDS_V1])
    }

    suspend fun setEnabledWeightExercisePackIds(ids: Set<String>) {
        context.dataStore.edit { prefs ->
            val encoded = encodeDelimitedIdSet(ids)
            if (encoded.isEmpty()) {
                prefs.remove(Keys.ENABLED_WEIGHT_EXERCISE_PACK_IDS_V1)
            } else {
                prefs[Keys.ENABLED_WEIGHT_EXERCISE_PACK_IDS_V1] = encoded
            }
        }
    }

    /** JSON snapshot of the in-progress weight live workout; null when none. */
    val liveWeightWorkoutDraftJson: Flow<String?> = context.dataStore.data.map { prefs ->
        prefs[Keys.LIVE_WEIGHT_WORKOUT_DRAFT_JSON_V1]
    }

    val liveWeightWorkoutNotificationSuppressed: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.LIVE_WEIGHT_WORKOUT_NOTIFICATION_SUPPRESSED_V1] ?: false
    }

    suspend fun setLiveWeightWorkoutDraftJson(json: String?) {
        context.dataStore.edit { prefs ->
            if (json.isNullOrBlank()) {
                prefs.remove(Keys.LIVE_WEIGHT_WORKOUT_DRAFT_JSON_V1)
            } else {
                prefs[Keys.LIVE_WEIGHT_WORKOUT_DRAFT_JSON_V1] = json
            }
        }
    }

    suspend fun setLiveWeightWorkoutNotificationSuppressed(suppressed: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.LIVE_WEIGHT_WORKOUT_NOTIFICATION_SUPPRESSED_V1] = suppressed
        }
    }

    val stretchGuidedTtsVoice: Flow<StretchGuidedTtsVoice> = context.dataStore.data.map { prefs ->
        when (prefs[Keys.STRETCH_GUIDED_TTS_VOICE]?.uppercase()) {
            "PREFER_FEMALE" -> StretchGuidedTtsVoice.PREFER_FEMALE
            "PREFER_MALE" -> StretchGuidedTtsVoice.PREFER_MALE
            else -> StretchGuidedTtsVoice.SYSTEM_DEFAULT
        }
    }

    suspend fun setStretchGuidedTtsVoice(voice: StretchGuidedTtsVoice) {
        context.dataStore.edit { prefs ->
            prefs[Keys.STRETCH_GUIDED_TTS_VOICE] = voice.name
        }
    }

    val stretchSoundStyle: Flow<StretchSoundStyle> = context.dataStore.data.map { prefs ->
        parseStretchSoundStyle(prefs[Keys.STRETCH_SOUND_STYLE])
    }

    suspend fun setStretchSoundStyle(style: StretchSoundStyle) {
        context.dataStore.edit { prefs ->
            prefs[Keys.STRETCH_SOUND_STYLE] = style.name
        }
    }

    val stretchGuidanceDetail: Flow<StretchGuidanceDetail> = context.dataStore.data.map { prefs ->
        parseStretchGuidanceDetail(prefs[Keys.STRETCH_GUIDANCE_DETAIL])
    }

    suspend fun setStretchGuidanceDetail(detail: StretchGuidanceDetail) {
        context.dataStore.edit { prefs ->
            prefs[Keys.STRETCH_GUIDANCE_DETAIL] = detail.name
        }
    }

    val bleHeartRateDeviceAddress: Flow<String?> = context.dataStore.data.map { prefs ->
        normalizeBluetoothAddressOrNull(prefs[Keys.BLE_HEART_RATE_DEVICE_ADDRESS])
    }

    suspend fun setBleHeartRateDeviceAddress(address: String?) {
        context.dataStore.edit { prefs ->
            val normalized = normalizeBluetoothAddressOrNull(address)
            if (normalized == null) prefs.remove(Keys.BLE_HEART_RATE_DEVICE_ADDRESS)
            else prefs[Keys.BLE_HEART_RATE_DEVICE_ADDRESS] = normalized
        }
    }

    val bleCscDeviceAddress: Flow<String?> = context.dataStore.data.map { prefs ->
        normalizeBluetoothAddressOrNull(prefs[Keys.BLE_CSC_DEVICE_ADDRESS])
    }

    suspend fun setBleCscDeviceAddress(address: String?) {
        context.dataStore.edit { prefs ->
            val normalized = normalizeBluetoothAddressOrNull(address)
            if (normalized == null) prefs.remove(Keys.BLE_CSC_DEVICE_ADDRESS)
            else prefs[Keys.BLE_CSC_DEVICE_ADDRESS] = normalized
        }
    }

    val bleConcept2DeviceAddress: Flow<String?> = context.dataStore.data.map { prefs ->
        normalizeBluetoothAddressOrNull(prefs[Keys.BLE_CONCEPT2_DEVICE_ADDRESS])
    }

    suspend fun setBleConcept2DeviceAddress(address: String?) {
        context.dataStore.edit { prefs ->
            val normalized = normalizeBluetoothAddressOrNull(address)
            if (normalized == null) prefs.remove(Keys.BLE_CONCEPT2_DEVICE_ADDRESS)
            else prefs[Keys.BLE_CONCEPT2_DEVICE_ADDRESS] = normalized
        }
    }

    val bleFtmsDeviceAddress: Flow<String?> = context.dataStore.data.map { prefs ->
        normalizeBluetoothAddressOrNull(prefs[Keys.BLE_FTMS_DEVICE_ADDRESS])
    }

    suspend fun setBleFtmsDeviceAddress(address: String?) {
        context.dataStore.edit { prefs ->
            val normalized = normalizeBluetoothAddressOrNull(address)
            if (normalized == null) prefs.remove(Keys.BLE_FTMS_DEVICE_ADDRESS)
            else prefs[Keys.BLE_FTMS_DEVICE_ADDRESS] = normalized
        }
    }

    val savedBleDevices: Flow<List<SavedBluetoothDevice>> = context.dataStore.data.map { prefs ->
        sanitizeSavedBluetoothDevices(
            decodeSavedBluetoothDevices(prefs[Keys.BLE_SAVED_DEVICES_JSON_V1])
        )
    }

    suspend fun setSavedBleDevices(devices: List<SavedBluetoothDevice>) {
        context.dataStore.edit { prefs ->
            val sanitized = sanitizeSavedBluetoothDevices(devices)
            if (sanitized.isEmpty()) {
                prefs.remove(Keys.BLE_SAVED_DEVICES_JSON_V1)
            } else {
                prefs[Keys.BLE_SAVED_DEVICES_JSON_V1] = encodeSavedBluetoothDevices(sanitized)
            }
        }
    }

    suspend fun upsertSavedBleDevice(device: SavedBluetoothDevice) {
        context.dataStore.edit { prefs ->
            val sanitized = sanitizeSavedBluetoothDevices(
                decodeSavedBluetoothDevices(prefs[Keys.BLE_SAVED_DEVICES_JSON_V1]) + device
            )
            if (sanitized.isEmpty()) {
                prefs.remove(Keys.BLE_SAVED_DEVICES_JSON_V1)
            } else {
                prefs[Keys.BLE_SAVED_DEVICES_JSON_V1] = encodeSavedBluetoothDevices(sanitized)
            }
        }
    }

    suspend fun removeSavedBleDevice(address: String) {
        context.dataStore.edit { prefs ->
            val normalized = normalizeBluetoothAddressOrNull(address)
            val filtered = sanitizeSavedBluetoothDevices(
                decodeSavedBluetoothDevices(prefs[Keys.BLE_SAVED_DEVICES_JSON_V1]).filterNot {
                    it.address == normalized
                }
            )
            if (filtered.isEmpty()) {
                prefs.remove(Keys.BLE_SAVED_DEVICES_JSON_V1)
            } else {
                prefs[Keys.BLE_SAVED_DEVICES_JSON_V1] = encodeSavedBluetoothDevices(filtered)
            }
        }
    }

    suspend fun ensureBleSavedDevicesMigration() {
        context.dataStore.edit { prefs ->
            if (!prefs[Keys.BLE_SAVED_DEVICES_JSON_V1].isNullOrBlank()) return@edit
            val legacyAddress = normalizeBluetoothAddressOrNull(prefs[Keys.BLE_HEART_RATE_DEVICE_ADDRESS])
                ?: return@edit
            prefs[Keys.BLE_SAVED_DEVICES_JSON_V1] = encodeSavedBluetoothDevices(
                listOf(
                    SavedBluetoothDevice(
                        address = legacyAddress,
                        kind = SavedBluetoothDeviceKind.HEART_RATE_MONITOR,
                    )
                )
            )
        }
    }

    val cyclingWheelCircumferenceMm: Flow<Int> = context.dataStore.data.map { prefs ->
        (prefs[Keys.CYCLING_WHEEL_CIRCUMFERENCE_MM] ?: 2105).coerceIn(500, 4000)
    }

    suspend fun setCyclingWheelCircumferenceMm(mm: Int) {
        context.dataStore.edit { prefs ->
            prefs[Keys.CYCLING_WHEEL_CIRCUMFERENCE_MM] = mm.coerceIn(500, 4000)
        }
    }

    /** Null = unset (zones use each workout’s peak BPM as a proxy max). */
    val heartRateMaxBpm: Flow<Int?> = context.dataStore.data.map { prefs ->
        prefs[Keys.HEART_RATE_MAX_BPM]?.trim()?.toIntOrNull()?.takeIf { it in 90..230 }
    }

    suspend fun setHeartRateMaxBpm(bpm: Int?) {
        context.dataStore.edit { prefs ->
            if (bpm == null || bpm !in 90..230) prefs.remove(Keys.HEART_RATE_MAX_BPM)
            else prefs[Keys.HEART_RATE_MAX_BPM] = bpm.toString()
        }
    }

    val heartRateAgeYears: Flow<Int?> = context.dataStore.data.map { prefs ->
        prefs[Keys.HEART_RATE_AGE_YEARS]?.trim()?.toIntOrNull()?.takeIf { it in 10..100 }
    }

    suspend fun setHeartRateAgeYears(age: Int?) {
        context.dataStore.edit { prefs ->
            if (age == null || age !in 10..100) prefs.remove(Keys.HEART_RATE_AGE_YEARS)
            else prefs[Keys.HEART_RATE_AGE_YEARS] = age.toString()
        }
    }

    val heartRateRestingBpm: Flow<Int?> = context.dataStore.data.map { prefs ->
        prefs[Keys.HEART_RATE_RESTING_BPM]?.trim()?.toIntOrNull()?.takeIf { it in 35..100 }
    }

    suspend fun setHeartRateRestingBpm(bpm: Int?) {
        context.dataStore.edit { prefs ->
            if (bpm == null || bpm !in 35..100) prefs.remove(Keys.HEART_RATE_RESTING_BPM)
            else prefs[Keys.HEART_RATE_RESTING_BPM] = bpm.toString()
        }
    }

    val heartRateZoneMethod: Flow<HeartRateZoneMethod> = context.dataStore.data.map { prefs ->
        when (prefs[Keys.HEART_RATE_ZONE_METHOD]?.trim()) {
            HeartRateZoneMethod.KARVONEN_HRR.name -> HeartRateZoneMethod.KARVONEN_HRR
            else -> HeartRateZoneMethod.PERCENT_MAX_HR
        }
    }

    suspend fun setHeartRateZoneMethod(method: HeartRateZoneMethod) {
        context.dataStore.edit { prefs ->
            prefs[Keys.HEART_RATE_ZONE_METHOD] = method.name
        }
    }

    val heartRateZoneInputs: Flow<HeartRateZoneInputs> = context.dataStore.data.map { prefs ->
        HeartRateZoneInputs(
            manualMaxBpm = prefs[Keys.HEART_RATE_MAX_BPM]?.trim()?.toIntOrNull()?.takeIf { it in 90..230 },
            ageYears = prefs[Keys.HEART_RATE_AGE_YEARS]?.trim()?.toIntOrNull()?.takeIf { it in 10..100 },
            restingBpm = prefs[Keys.HEART_RATE_RESTING_BPM]?.trim()?.toIntOrNull()?.takeIf { it in 35..100 },
            method = when (prefs[Keys.HEART_RATE_ZONE_METHOD]?.trim()) {
                HeartRateZoneMethod.KARVONEN_HRR.name -> HeartRateZoneMethod.KARVONEN_HRR
                else -> HeartRateZoneMethod.PERCENT_MAX_HR
            },
        )
    }

    suspend fun applyHeartRateZoneSettings(
        maxBpm: Int?,
        ageYears: Int?,
        restingBpm: Int?,
        method: HeartRateZoneMethod,
    ) {
        context.dataStore.edit { prefs ->
            if (maxBpm == null || maxBpm !in 90..230) prefs.remove(Keys.HEART_RATE_MAX_BPM)
            else prefs[Keys.HEART_RATE_MAX_BPM] = maxBpm.toString()
            if (ageYears == null || ageYears !in 10..100) prefs.remove(Keys.HEART_RATE_AGE_YEARS)
            else prefs[Keys.HEART_RATE_AGE_YEARS] = ageYears.toString()
            if (restingBpm == null || restingBpm !in 35..100) prefs.remove(Keys.HEART_RATE_RESTING_BPM)
            else prefs[Keys.HEART_RATE_RESTING_BPM] = restingBpm.toString()
            prefs[Keys.HEART_RATE_ZONE_METHOD] = method.name
        }
    }

    /** When true, show the global heart-rate sensor strip (hidden on cardio routes). Default on for existing behavior. */
    val heartRateBannerExpanded: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.HEART_RATE_BANNER_EXPANDED] ?: true
    }

    suspend fun setHeartRateBannerExpanded(expanded: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.HEART_RATE_BANNER_EXPANDED] = expanded
        }
    }

    val useAppWithoutNostrAccount: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.USE_APP_WITHOUT_NOSTR_ACCOUNT_V1] == true
    }

    val firstRunSetupCompleted: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.FIRST_RUN_SETUP_COMPLETED_V1] == true
    }

    val hasUsedNostrIdentity: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.HAS_USED_NOSTR_IDENTITY_V1] == true
    }

    val lastKnownDataRelayUrls: Flow<List<String>> = context.dataStore.data.map { prefs ->
        decodeStringList(prefs[Keys.LAST_KNOWN_DATA_RELAYS_JSON_V1])
    }

    /** Local-only profile (no Nostr identity). */
    val localProfileDisplayName: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[Keys.LOCAL_PROFILE_DISPLAY_NAME_V1].orEmpty()
    }

    val localProfilePictureUrl: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[Keys.LOCAL_PROFILE_PICTURE_URL_V1].orEmpty()
    }

    val localProfileBio: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[Keys.LOCAL_PROFILE_BIO_V1].orEmpty()
    }

    val launchPadTileOrder: Flow<List<LaunchPadTileId>> = context.dataStore.data.map { prefs ->
        decodeLaunchPadTileOrder(prefs[Keys.LAUNCH_PAD_TILE_ORDER_JSON_V1])
    }

    val launchPadHiddenTiles: Flow<Set<LaunchPadTileId>> = context.dataStore.data.map { prefs ->
        decodeLaunchPadHiddenTiles(prefs[Keys.LAUNCH_PAD_HIDDEN_TILES_JSON_V1])
    }

    suspend fun setLocalProfileDisplayName(value: String) {
        context.dataStore.edit { prefs ->
            val t = value.trim()
            if (t.isEmpty()) prefs.remove(Keys.LOCAL_PROFILE_DISPLAY_NAME_V1)
            else prefs[Keys.LOCAL_PROFILE_DISPLAY_NAME_V1] = t
        }
    }

    suspend fun setLocalProfilePictureUrl(value: String) {
        context.dataStore.edit { prefs ->
            val t = value.trim()
            if (t.isEmpty()) prefs.remove(Keys.LOCAL_PROFILE_PICTURE_URL_V1)
            else prefs[Keys.LOCAL_PROFILE_PICTURE_URL_V1] = t
        }
    }

    suspend fun setLocalProfileBio(value: String) {
        context.dataStore.edit { prefs ->
            val t = value.trim()
            if (t.isEmpty()) prefs.remove(Keys.LOCAL_PROFILE_BIO_V1)
            else prefs[Keys.LOCAL_PROFILE_BIO_V1] = t
        }
    }

    suspend fun setLaunchPadTileOrder(order: List<LaunchPadTileId>) {
        context.dataStore.edit { prefs ->
            prefs[Keys.LAUNCH_PAD_TILE_ORDER_JSON_V1] = encodeLaunchPadTileOrder(order)
        }
    }

    suspend fun setLaunchPadHiddenTiles(hiddenTileIds: Set<LaunchPadTileId>) {
        context.dataStore.edit { prefs ->
            val normalized = normalizeLaunchPadHiddenTiles(hiddenTileIds)
            if (normalized.isEmpty()) {
                prefs.remove(Keys.LAUNCH_PAD_HIDDEN_TILES_JSON_V1)
            } else {
                prefs[Keys.LAUNCH_PAD_HIDDEN_TILES_JSON_V1] = encodeLaunchPadHiddenTiles(normalized)
            }
        }
    }

    suspend fun setUseAppWithoutNostrAccount(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.USE_APP_WITHOUT_NOSTR_ACCOUNT_V1] = enabled
        }
    }

    suspend fun setFirstRunSetupCompleted(completed: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.FIRST_RUN_SETUP_COMPLETED_V1] = completed
        }
    }

    suspend fun rememberNostrRelayUsage(dataRelayUrls: List<String>) {
        context.dataStore.edit { prefs ->
            prefs[Keys.HAS_USED_NOSTR_IDENTITY_V1] = true
            prefs[Keys.LAST_KNOWN_DATA_RELAYS_JSON_V1] = encodeStringList(dataRelayUrls.distinct().sorted())
        }
    }

    suspend fun hasUsedNostrIdentityNow(): Boolean =
        context.dataStore.data.map { prefs -> prefs[Keys.HAS_USED_NOSTR_IDENTITY_V1] == true }.first()

    suspend fun peekLastKnownDataRelayUrls(): List<String> =
        context.dataStore.data.map { prefs ->
            decodeStringList(prefs[Keys.LAST_KNOWN_DATA_RELAYS_JSON_V1])
        }.first()

    val mediaKeysSplitApplied: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.MEDIA_KEYS_SPLIT_V1] == true
    }

    suspend fun restoreMediaKeysSplitFlag(applied: Boolean) {
        context.dataStore.edit { prefs ->
            if (applied) prefs[Keys.MEDIA_KEYS_SPLIT_V1] = true
            else prefs.remove(Keys.MEDIA_KEYS_SPLIT_V1)
        }
    }

    suspend fun peekProgramDashboardStretchLaunchJson(): String? =
        context.dataStore.data.map { prefs ->
            prefs[Keys.PROGRAM_DASHBOARD_STRETCH_LAUNCH_JSON_V1]?.takeIf { it.isNotBlank() }
        }.first()

    suspend fun peekProgramDashboardHeatColdLaunchJson(): String? =
        context.dataStore.data.map { prefs ->
            prefs[Keys.PROGRAM_DASHBOARD_HEAT_COLD_LAUNCH_JSON_V1]?.takeIf { it.isNotBlank() }
        }.first()

    suspend fun peekProgramDashboardUnifiedRoutineLaunchJson(): String? =
        context.dataStore.data.map { prefs ->
            prefs[Keys.PROGRAM_DASHBOARD_UNIFIED_ROUTINE_LAUNCH_JSON_V1]?.takeIf { it.isNotBlank() }
        }.first()

    suspend fun setProgramDashboardStretchLaunchJson(json: String?) {
        context.dataStore.edit { prefs ->
            if (json.isNullOrBlank()) prefs.remove(Keys.PROGRAM_DASHBOARD_STRETCH_LAUNCH_JSON_V1)
            else prefs[Keys.PROGRAM_DASHBOARD_STRETCH_LAUNCH_JSON_V1] = json
        }
    }

    /** Returns payload and clears the key (at most once). */
    suspend fun consumeProgramDashboardStretchLaunchJson(): String? {
        var out: String? = null
        context.dataStore.edit { prefs ->
            val v = prefs[Keys.PROGRAM_DASHBOARD_STRETCH_LAUNCH_JSON_V1]
            if (!v.isNullOrBlank()) {
                out = v
                prefs.remove(Keys.PROGRAM_DASHBOARD_STRETCH_LAUNCH_JSON_V1)
            }
        }
        return out
    }

    suspend fun setProgramDashboardHeatColdLaunchJson(json: String?) {
        context.dataStore.edit { prefs ->
            if (json.isNullOrBlank()) prefs.remove(Keys.PROGRAM_DASHBOARD_HEAT_COLD_LAUNCH_JSON_V1)
            else prefs[Keys.PROGRAM_DASHBOARD_HEAT_COLD_LAUNCH_JSON_V1] = json
        }
    }

    suspend fun consumeProgramDashboardHeatColdLaunchJson(): String? {
        var out: String? = null
        context.dataStore.edit { prefs ->
            val v = prefs[Keys.PROGRAM_DASHBOARD_HEAT_COLD_LAUNCH_JSON_V1]
            if (!v.isNullOrBlank()) {
                out = v
                prefs.remove(Keys.PROGRAM_DASHBOARD_HEAT_COLD_LAUNCH_JSON_V1)
            }
        }
        return out
    }

    suspend fun setProgramDashboardUnifiedRoutineLaunchJson(json: String?) {
        context.dataStore.edit { prefs ->
            if (json.isNullOrBlank()) prefs.remove(Keys.PROGRAM_DASHBOARD_UNIFIED_ROUTINE_LAUNCH_JSON_V1)
            else prefs[Keys.PROGRAM_DASHBOARD_UNIFIED_ROUTINE_LAUNCH_JSON_V1] = json
        }
    }

    suspend fun consumeProgramDashboardUnifiedRoutineLaunchJson(): String? {
        var out: String? = null
        context.dataStore.edit { prefs ->
            val v = prefs[Keys.PROGRAM_DASHBOARD_UNIFIED_ROUTINE_LAUNCH_JSON_V1]
            if (!v.isNullOrBlank()) {
                out = v
                prefs.remove(Keys.PROGRAM_DASHBOARD_UNIFIED_ROUTINE_LAUNCH_JSON_V1)
            }
        }
        return out
    }

    suspend fun clearPersonalData() {
        context.dataStore.edit { prefs ->
            prefs.remove(Keys.SELECTED_GOAL_IDS)
            prefs.remove(Keys.GOALS_JSON_V1)
            prefs.remove(Keys.GYM_MEMBERSHIP)
            prefs.remove(Keys.OWNED_EQUIPMENT_JSON_V1)
            prefs.remove(Keys.TRAINING_PROFILE_JSON_V1)
            prefs.remove(Keys.COACH_REVIEW_JSON_V1)
            prefs.remove(Keys.COACH_WEEKLY_ARCHIVE_JSON_V1)
            prefs.remove(Keys.COACH_SEEN_GENERATED_AT_V1)
            prefs.remove(Keys.STANDARD_RESULTS_JSON_V1)
            prefs.remove(Keys.CUSTOM_STANDARDS_JSON_V1)
            prefs.remove(Keys.BLE_HEART_RATE_DEVICE_ADDRESS)
            prefs.remove(Keys.BLE_CSC_DEVICE_ADDRESS)
            prefs.remove(Keys.BLE_FTMS_DEVICE_ADDRESS)
            prefs.remove(Keys.BLE_SAVED_DEVICES_JSON_V1)
            prefs.remove(Keys.LOCAL_PROFILE_DISPLAY_NAME_V1)
            prefs.remove(Keys.LOCAL_PROFILE_PICTURE_URL_V1)
            prefs.remove(Keys.LOCAL_PROFILE_BIO_V1)
        }
    }

    suspend fun clearProgramLaunchTargets() {
        context.dataStore.edit { prefs ->
            prefs.remove(Keys.PROGRAM_DASHBOARD_STRETCH_LAUNCH_JSON_V1)
            prefs.remove(Keys.PROGRAM_DASHBOARD_HEAT_COLD_LAUNCH_JSON_V1)
            prefs.remove(Keys.PROGRAM_DASHBOARD_UNIFIED_ROUTINE_LAUNCH_JSON_V1)
        }
    }

    suspend fun clearAllData() {
        context.dataStore.edit { prefs ->
            prefs.clear()
        }
    }
}

private fun parseWeightKg(raw: String?, unitKey: String?): Double? {
    val v = raw?.trim()?.toDoubleOrNull() ?: return null
    if (v <= 0) return null
    return when (unitKey) {
        "KG" -> v
        else -> v * 0.453592
    }
}

private fun normalizeBluetoothAddressOrNull(address: String?): String? =
    address?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }

private fun sanitizeSavedBluetoothDevices(
    devices: List<SavedBluetoothDevice>
): List<SavedBluetoothDevice> =
    devices
        .mapNotNull { device ->
            val normalizedAddress = normalizeBluetoothAddressOrNull(device.address) ?: return@mapNotNull null
            device.copy(
                address = normalizedAddress,
                name = device.name?.trim()?.takeIf { it.isNotEmpty() }
            )
        }
        .sortedByDescending { it.lastConnectedEpochMillis ?: 0L }
        .distinctBy { it.address }

private fun decodeDelimitedIdSet(raw: String?): Set<String> =
    raw.orEmpty()
        .split(",")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toSet()

private fun encodeDelimitedIdSet(ids: Set<String>): String =
    ids
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .sorted()
        .joinToString(",")

private fun encodeStringList(items: List<String>): String =
    Json.encodeToString(ListSerializer(String.serializer()), items)

private fun decodeStringList(raw: String?): List<String> {
    if (raw.isNullOrBlank()) return emptyList()
    return try {
        Json.decodeFromString(ListSerializer(String.serializer()), raw)
    } catch (_: Exception) {
        emptyList()
    }
}

/** Unknown or missing values fall back to [StretchSoundStyle.SOFT_CHIME]. */
fun parseStretchSoundStyle(raw: String?): StretchSoundStyle =
    StretchSoundStyle.entries.firstOrNull { it.name == raw?.uppercase() } ?: StretchSoundStyle.SOFT_CHIME

/** Unknown or missing values fall back to [StretchGuidanceDetail.FULL] (what the voice always did). */
fun parseStretchGuidanceDetail(raw: String?): StretchGuidanceDetail =
    StretchGuidanceDetail.entries.firstOrNull { it.name == raw?.uppercase() } ?: StretchGuidanceDetail.FULL
