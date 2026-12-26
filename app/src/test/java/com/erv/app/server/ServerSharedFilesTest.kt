package com.erv.app.server

import com.erv.app.heatcold.HeatColdSession
import com.erv.app.data.TemperatureUnit
import com.erv.app.heatcold.stableLegacyHeatColdSessionId
import com.erv.app.lighttherapy.LightSession
import com.erv.app.lighttherapy.stableLegacyLightSessionId
import com.erv.app.nostr.CatalogSync
import com.erv.app.nostr.ERV_BUILTIN_CATALOG_VERSION
import com.erv.app.stretching.StretchCatalogRoot
import com.erv.app.stretching.StretchSession
import com.erv.app.stretching.stableLegacyStretchSessionId
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The files the server shares with the app: its built-in lists (`server/catalogs`) and the ids the
 * app gives old sessions that have none (`shared/test-cases/legacy_ids.json`). The server's tests read
 * the same files. After changing a built-in list, rewrite them with:
 * `ERV_WRITE_SHARED=1 ./gradlew testDebugUnitTest --tests '*ServerSharedFilesTest*'`
 */
class ServerSharedFilesTest {

    private val root: File = generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
        .first { File(it, "shared/test-cases").isDirectory }

    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true; prettyPrint = true; prettyPrintIndent = "  " }

    private fun sameAsFile(path: String, expected: JsonObject) {
        val file = File(root, path)
        if (System.getenv("ERV_WRITE_SHARED") != null) {
            file.parentFile?.mkdirs()
            file.writeText(json.encodeToString(JsonObject.serializer(), expected) + "\n")
        }
        assertEquals("$path is out of date", expected, json.parseToJsonElement(file.readText()))
    }

    private fun catalog(entries: List<JsonElement>) = buildJsonObject {
        put("about", JsonPrimitive("Made from the app by ServerSharedFilesTest. Don't edit by hand."))
        put("catalogVersion", JsonPrimitive(ERV_BUILTIN_CATALOG_VERSION))
        put("entries", JsonArray(entries))
    }

    private inline fun <reified T> List<T>.asJson(): List<JsonElement> =
        map { json.parseToJsonElement(json.encodeToString(kotlinx.serialization.serializer<T>(), it)) }

    @Test
    fun the_servers_built_in_lists_are_the_apps() {
        val exercises = CatalogSync.bundledWeightCatalogPayload().exercises
        val stretches = json.decodeFromString(
            StretchCatalogRoot.serializer(),
            File(root, "app/src/main/assets/stretch_catalog.json").readText(),
        ).stretches
        val cardio = CatalogSync.bundledCardioCatalogPayload().activities
        assertTrue(exercises.size > 100 && stretches.size > 30 && cardio.size > 10)
        sameAsFile("server/catalogs/exercises.json", catalog(exercises.asJson()))
        sameAsFile("server/catalogs/stretches.json", catalog(stretches.asJson()))
        sameAsFile("server/catalogs/cardio_activities.json", catalog(cardio.asJson()))
    }

    @Test
    fun ids_of_old_sessions_are_the_shared_ones() {
        val at = 1_714_564_800L
        val cases = mutableListOf<JsonElement>()
        fun add(type: String, session: JsonElement, id: String) {
            cases += buildJsonObject {
                put("type", JsonPrimitive(type))
                put("session", session)
                put("id", JsonPrimitive(id))
            }
        }
        val temps = listOf(null, 0.0, 175.0, 40.55, 104.5, 0.1 + 0.2, 0.001, 0.00012, 9_999_999.0, 10_000_000.0, 12_345_678.9, -5.25)
        temps.forEachIndexed { i, temp ->
            val unit = if (temp == null) null else TemperatureUnit.entries[i % TemperatureUnit.entries.size]
            val s = HeatColdSession(durationSeconds = 600 + i, tempValue = temp, tempUnit = unit, loggedAtEpochSeconds = at + i)
            add("heat_cold_session", json.encodeToJsonElement(HeatColdSession.serializer(), s), stableLegacyHeatColdSessionId(s))
        }
        listOf(
            LightSession(minutes = 10, loggedAtEpochSeconds = at),
            LightSession(minutes = 12, deviceId = "d-1", deviceName = "Röd Panel ☀", routineId = "r-1", routineName = "Morning", loggedAtEpochSeconds = at),
            LightSession(minutes = 12, deviceName = "Panel", loggedAtEpochSeconds = 0),
        ).forEach { add("light_session", json.encodeToJsonElement(LightSession.serializer(), it), stableLegacyLightSessionId(it)) }
        listOf(
            StretchSession(loggedAtEpochSeconds = at),
            StretchSession(routineId = "r-1", routineName = "Evening", stretchIds = listOf("a", "b"), totalMinutes = 9, loggedAtEpochSeconds = at),
            StretchSession(stretchIds = listOf("a"), totalMinutes = 1, loggedAtEpochSeconds = at),
        ).forEach { add("stretch_session", json.encodeToJsonElement(StretchSession.serializer(), it), stableLegacyStretchSessionId(it)) }
        sameAsFile(
            "shared/test-cases/legacy_ids.json",
            buildJsonObject {
                put("about", JsonPrimitive("Ids the app works out for sessions stored without one, made by ServerSharedFilesTest. The server must work out the same (server/tests/shared.rs)."))
                put("cases", JsonArray(cases))
            },
        )
    }
}
