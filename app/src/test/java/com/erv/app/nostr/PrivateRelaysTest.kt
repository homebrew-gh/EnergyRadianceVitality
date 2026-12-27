package com.erv.app.nostr

import com.erv.app.cardio.*
import com.erv.app.data.BodyWeightUnit
import com.erv.app.ui.cardio.buildCardioWorkoutKind1Draft
import com.erv.app.ui.weighttraining.buildWeightWorkoutKind1Draft
import com.erv.app.weighttraining.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList

/** INVARIANTS H11: what still goes to relays once the phone has a server, and what doesn't. */
class PrivateRelaysTest {
    /** A relay that takes everything and remembers it. */
    private class Relay : AutoCloseable {
        val heard = CopyOnWriteArrayList<JsonArray>()
        private val server = MockWebServer()
        val url: String
        init {
            repeat(4) {
                server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val m = Json.parseToJsonElement(text).jsonArray
                        heard += m
                        when (m[0].jsonPrimitive.content) {
                            "EVENT" -> webSocket.send("""["OK",${m[1].jsonObject["id"]},true,""]""")
                            "REQ" -> webSocket.send("""["EOSE",${m[1]}]""")
                        }
                    }
                    override fun onOpen(webSocket: WebSocket, response: Response) {}
                }))
            }
            server.start()
            url = "ws://127.0.0.1:${server.port}"
        }
        fun events() = heard.filter { it[0].jsonPrimitive.content == "EVENT" }.map { it[1].jsonObject }
        fun asked() = heard.filter { it[0].jsonPrimitive.content == "REQ" }
        override fun close() = server.shutdown()
    }

    private val signer = LocalSigner(ByteArray(32) { 7 })
    @get:org.junit.Rule val tmp = org.junit.rules.TemporaryFolder()
    private val context: android.content.Context = object : android.content.ContextWrapper(null) {
        override fun getApplicationContext(): android.content.Context = this
        override fun getFilesDir(): File = tmp.root
    }
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    @After fun back() { PrivateRelays.off = false; scope.cancel() }

    private fun with(work: suspend (Relay, RelayPool) -> Unit) = Relay().use { relay ->
        runBlocking {
            val pool = RelayPool(signer, OkHttpClient(), scope = scope)
            pool.setRelays(listOf(relay.url))
            assertTrue(pool.awaitAtLeastOneConnected(5_000))
            work(relay, pool)
            pool.setRelays(emptyList())
        }
    }

    /** Every way the app has of putting private data on a relay, or asking for it. */
    private suspend fun everyPrivateWay(relay: Relay, pool: RelayPool): Boolean {
        val said = EncryptedKind30078Publish.publishDetailed(pool, signer, "erv/weight/2024-05-01", """{"workouts":["made up"]}""", listOf(relay.url))
        val raw = signer.sign(UnsignedEvent(signer.publicKey, 1_714_600_000, 30078, listOf(listOf("d", "erv/settings")), "made up"))
        pool.publish(raw)
        pool.publishToRelayUrls(raw, listOf(relay.url))
        fetchLatestKind30078Snapshot(pool, signer.publicKey, timeoutMs = 1_500)
        fetchLatestKind30078ForDTags(pool, signer.publicKey, listOf("erv/settings"), timeoutMs = 1_500, signer = signer)
        withTimeoutOrNull(500) { runLiveKind30078Subscription(context, pool, signer.publicKey, signer) { } }
        // What waits in line for a relay is sent by whoever asks next.
        RelayPublishOutbox.get(context).let { it.enqueueAll(listOf("erv/goals" to """{"goals":["made up"]}""")); it.kickDrain(pool, signer, listOf(relay.url)) }
        return said.ok
    }

    @Test fun connected_phone_publishes_nothing_private() {
        // Without a server it all goes out as before, so the test does listen.
        // The outbox is one for the whole app, and other tests put things in it.
        runBlocking { RelayPublishOutbox.get(context).clear() }
        with { relay, pool ->
            assertTrue(everyPrivateWay(relay, pool))
            assertEquals(
                listOf("erv/goals", "erv/settings", "erv/weight/2024-05-01"),
                relay.events().filter { it["kind"]!!.jsonPrimitive.int == 30078 }.map { e -> e["tags"]!!.jsonArray.first { it.jsonArray[0].jsonPrimitive.content == "d" }.jsonArray[1].jsonPrimitive.content }.distinct().sorted(),
            )
            assertTrue(relay.asked().isNotEmpty())
        }
        PrivateRelays.off = true
        with { relay, pool ->
            assertTrue("[H11] a save that needs no relay was called a failure", everyPrivateWay(relay, pool))
            Thread.sleep(200)
            assertEquals("[H11] private data went to a relay", emptyList<Any>(), relay.heard.toList())
            assertNull("[H11] pictures for the private backup have somewhere to go", BlossomEndpoints.resolvePrivateBackupOrigin("https://example.invalid", listOf("wss://example.invalid")))
            // Sharing publicly goes on.
            val shared = Kind1SocialShare.publishTo(pool, listOf(relay.url), signer, Kind1ShareDraft("Completed: a made-up walk", emptyList()), "yes", "none", "no")
            assertTrue(shared.ok)
            assertEquals(listOf(1), relay.events().map { it["kind"]!!.jsonPrimitive.int })
        }
    }

    /** What the app would need to take something off a relay or Blossom isn't anywhere in it. */
    @Test fun nothing_is_ever_deleted_from_a_relay() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "app/src/main/java").isDirectory }
        val sources = File(root, "app/src/main/java").walk().filter { it.extension == "kt" }.toList()
        assertTrue(sources.size > 100)
        for (f in sources) {
            val text = f.readText()
            assertFalse("[H11] ${f.name} makes a deletion request", Regex("""kind\s*=\s*5\b""").containsMatchIn(text))
            assertFalse("[H11] ${f.name} deletes over the network", Regex("""\.delete\(\s*\)\s*\.build|method\("DELETE"""").containsMatchIn(text))
            if (f.name != "NostrClient.kt" && f.name != "RemoteSigner.kt") assertFalse("[H11] ${f.name} talks to relays around the check", text.contains("[\"EVENT\""))
        }
    }

    @Test fun share_is_what_was_shown() {
        val lifts = WeightLibraryState(exercises = listOf(WeightExercise("lift-a", "Made-up press", "chest", WeightPushPull.PUSH, WeightEquipment.BARBELL)))
        val workout = WeightWorkoutSession(id = "secret-id", source = WeightWorkoutSource.LIVE, entries = listOf(WeightWorkoutEntry("lift-a", listOf(WeightSet(5, 50.0)))))
        val walk = CardioSession(
            id = "secret-walk", activity = CardioActivitySnapshot(CardioBuiltinActivity.WALK, displayLabel = "Walk"), durationMinutes = 30, distanceMeters = 2500.0,
            startEpochSeconds = 1_714_600_123, gpsTrack = CardioGpsTrack(listOf(CardioGpsPoint(12.345678, 98.765432, 1_714_600_123))),
        )
        val picture = "https://example.invalid/map.png"
        val drafts = listOf(
            buildWeightWorkoutKind1Draft(workout, lifts, LocalDate.of(2024, 5, 1), BodyWeightUnit.KG, "hello", "gym"),
            buildCardioWorkoutKind1Draft(walk, CardioDistanceUnit.KILOMETERS),
            buildCardioWorkoutKind1Draft(walk, CardioDistanceUnit.KILOMETERS, picture),
        )
        // The map is the one thing added after the preview, which says so. Its address is all it adds.
        assertEquals("[H11]", drafts[1].content.lines().filter { it.isNotBlank() }.toSet(), drafts[2].content.replace(picture, "").lines().filter { it.isNotBlank() }.toSet())
        PrivateRelays.off = true
        with { relay, pool ->
            for (d in drafts) assertTrue(Kind1SocialShare.publishTo(pool, listOf(relay.url), signer, d, "", "", "").ok)
            val sent = relay.events()
            assertEquals("[H11] more went out than was asked for", drafts.size, sent.size)
            drafts.zip(sent).forEach { (shown, event) ->
                assertEquals("[H11] the note isn't what was shown", shown.content, event["content"]!!.jsonPrimitive.content)
                assertEquals("[H11]", shown.tags, event["tags"]!!.jsonArray.map { t -> t.jsonArray.map { it.jsonPrimitive.content } })
                val whole = event.toString()
                for (secret in listOf("secret", "12.345", "98.765", "1714600123")) assertFalse("[H11] the note holds $secret", secret in whole)
                // Hashtags are in the text too, so nothing is tagged that wasn't shown.
                for (t in shown.tags) if (t[0] == "t") assertTrue("[H11] ${t[1]} isn't in the preview", shown.content.contains("#${t[1]}", ignoreCase = true))
            }
        }
    }

    // --- a signer elsewhere (NIP-46) ---

    @Test fun a_bunker_signs_one_sign_in() = runBlocking {
        val owner = LocalSigner(ByteArray(32) { 9 })
        val bunkerKey = ByteArray(32) { 11 }
        val bunker = LocalSigner(bunkerKey)
        val asked = CopyOnWriteArrayList<String>()
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val m = Json.parseToJsonElement(text).jsonArray
                    if (m[0].jsonPrimitive.content != "EVENT") return
                    val event = NostrEvent.fromJson(m[1].jsonObject)
                    val shared = Nip44.getConversationKey(bunkerKey, Hex.decode(event.pubkey))
                    val ask = Json.parseToJsonElement(Nip44.decrypt(event.content, shared)).jsonObject
                    val method = ask["method"]!!.jsonPrimitive.content
                    val params = ask["params"]!!.jsonArray.map { it.jsonPrimitive.content }
                    asked += (listOf(method) + params.take(3)).joinToString(" ")
                    scope.launch {
                        val result = when (method) {
                            "connect" -> "ack"
                            "get_public_key" -> owner.publicKey
                            else -> Json.parseToJsonElement(params[0]).jsonObject.let { u ->
                                owner.sign(UnsignedEvent(owner.publicKey, u["created_at"]!!.jsonPrimitive.long, u["kind"]!!.jsonPrimitive.int, emptyList(), u["content"]!!.jsonPrimitive.content)).toJson()
                            }
                        }
                        val body = buildJsonObject { put("id", ask["id"]!!); put("result", result) }.toString()
                        val answer = bunker.sign(UnsignedEvent(bunker.publicKey, event.createdAt, 24133, listOf(listOf("p", event.pubkey)), Nip44.encrypt(body, shared)))
                        // Someone else on the relay can't answer in its place.
                        val fake = LocalSigner(ByteArray(32) { 13 })
                        webSocket.send("""["EVENT","signer",${fake.sign(UnsignedEvent(fake.publicKey, event.createdAt, 24133, emptyList(), "nonsense")).toJson()}]""")
                        webSocket.send("""["EVENT","signer",${answer.toJson()}]""")
                    }
                }
            }))
            server.start()
            val link = "bunker://${bunker.publicKey}?relay=${java.net.URLEncoder.encode("ws://127.0.0.1:${server.port}", "UTF-8")}&secret=s3"
            val signed = RemoteSigner.use(link, {}, allowWs = true) { s ->
                assertEquals(owner.publicKey, s.publicKey)
                s.sign(UnsignedEvent(s.publicKey, 1_714_600_000, 27235, emptyList(), ""))
            }
            assertEquals(owner.publicKey, signed.pubkey)
            assertEquals("connect ${bunker.publicKey} s3 sign_event:27235", asked[0])
            // Nothing unencrypted, and only a real link.
            for (bad in listOf("https://example.invalid", "bunker://abc?relay=wss://example.invalid", link)) {
                val problem = runCatching { RemoteSigner.use(bad, {}) { } }.exceptionOrNull()
                assertTrue("$bad: $problem", problem is RemoteSignerException)
            }
        }
        assertNotNull(asked)
    }
}
