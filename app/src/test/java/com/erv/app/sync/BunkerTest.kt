package com.erv.app.sync

import com.erv.app.nostr.LocalSigner
import com.erv.app.nostr.RemoteSigner
import com.erv.app.nostr.RemoteSignerException
import com.erv.app.nostr.UnsignedEvent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Signing in with a signer elsewhere (NIP-46): a made-up relay with a made-up signer behind it, and ERV's real server. */
internal class BunkerTest : SyncTestBase() {
    /** The signer's own key and the person's are two keys, as they are in a real one. */
    private class Bunker(private val answer: (method: String, params: List<String>) -> Pair<String?, String?>? = { _, _ -> null }) {
        val person = LocalSigner(ByteArray(32) { 7 }); private val own = LocalSigner(ByteArray(32) { 9 })
        val relay = MockWebServer(); val heard = ArrayList<String>(); val wire = ArrayList<String>()
        init { relay.enqueue(MockResponse().withWebSocketUpgrade(Listener())); relay.start() }
        val link get() = "bunker://${own.publicKey}?relay=${relay.url("/").toString().replace("http", "ws").replace(":", "%3A")}&secret=moon"

        inner class Listener : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                synchronized(wire) { wire += text }
                val m = Json.parseToJsonElement(text).jsonArray
                if (m[0].jsonPrimitive.content != "EVENT") return
                val from = m[1].jsonObject.getValue("pubkey").jsonPrimitive.content
                val asked = runBlocking { own.nip44Decrypt(m[1].jsonObject.getValue("content").jsonPrimitive.content, from) }.let(Json::parseToJsonElement).jsonObject
                val id = asked.getValue("id").jsonPrimitive.content
                val method = asked.getValue("method").jsonPrimitive.content; val params = asked.getValue("params").jsonArray.map { it.jsonPrimitive.content }
                heard += method
                fun say(result: String?, error: String?) {
                    val e = runBlocking { own.sign(UnsignedEvent(own.publicKey, System.currentTimeMillis() / 1000, 24133, listOf(listOf("p", from)), own.nip44Encrypt(obj("id" to id, "result" to result, "error" to error).toString(), from))) }
                    webSocket.send("""["EVENT","signer",${e.toJson()}]""")
                }
                answer(method, params)?.let { (r, e) -> say(r, e); if (r != "auth_url") return }
                when (method) {
                    "connect" -> if (params[1] == "moon") say("ack", null) else say(null, "wrong secret")
                    "get_public_key" -> say(person.publicKey, null)
                    "sign_event" -> say(runBlocking { person.sign(unsigned(Shaper.parse(params[0]))) }.toJson().toString(), null)
                }
            }
        }
        private fun unsigned(o: JsonObject) = UnsignedEvent(person.publicKey, o.long("created_at")!!, o.long("kind")!!.toInt(), o.getValue("tags").jsonArray.map { t -> t.jsonArray.map { it.jsonPrimitive.content } }, o.str("content")!!)
    }

    private fun signIn(b: Bunker, link: String = b.link, onApprove: (String) -> Unit = {}): Session {
        val s = server(key = b.person.publicKey); val p = phone(s)
        val session = Session(MemoryShelf(), CATALOG, allowHttp = true, now = { p.clock })
        p.clock = System.currentTimeMillis() / 1000
        runBlocking { session.useAddress(s.url); RemoteSigner.use(link, onApprove, allowWs = true) { session.signInWithNostr(p.stores, it) } }
        return session
    }
    private fun problem(work: () -> Unit): String = try { work(); fail("it went through"); "" } catch (e: RemoteSignerException) { e.message!! }

    @Test fun sign_in_with_a_bunker() {
        val b = Bunker()
        assertEquals("sam", signIn(b).account.value.username)
        assertEquals(listOf("connect", "get_public_key", "sign_event"), b.heard)
        // The relay sees who talks to whom, and nothing of the sign-in.
        assertTrue(b.wire.none { "moon" in it || b.person.publicKey in it || "sign_event" in it })
    }

    @Test fun the_signer_can_ask_first() {
        val pages = ArrayList<String>()
        val b = Bunker { m, _ -> if (m == "connect") "auth_url" to "https://signer.example/approve" else null }
        assertTrue(signIn(b) { pages += it }.account.value.signedIn)
        assertEquals(listOf("https://signer.example/approve"), pages)
    }

    @Test fun what_goes_wrong_is_said() {
        assertTrue(problem { signIn(Bunker(), link = Bunker().link.replace("moon", "sun")) }.contains("wrong secret"))
        assertTrue(problem { signIn(Bunker { m, _ -> if (m == "sign_event") null to "denied" else null }) }.contains("denied"))
        assertTrue(problem { signIn(Bunker { m, _ -> if (m == "get_public_key") "nonsense" to null else null }) }.contains("no sense"))
        val gone = Bunker(); val link = gone.link; gone.relay.shutdown()
        assertTrue(problem { signIn(Bunker(), link) }.contains("can't be reached"))
        for (bad in listOf("", "nostrconnect://x", "bunker://abc?relay=wss%3A%2F%2Fr.example", "bunker://${"ab".repeat(32)}")) {
            assertFalse(problem { runBlocking { RemoteSigner.use(bad, {}) {} } }.isBlank())
        }
        // Without the test's exception, a relay has to be encrypted.
        assertTrue(problem { runBlocking { RemoteSigner.use(link, {}) {} } }.contains("wss://"))
    }
}
