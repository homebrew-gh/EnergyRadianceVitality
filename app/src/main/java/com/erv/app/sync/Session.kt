package com.erv.app.sync

import com.erv.app.local.LocalStores
import com.erv.app.nostr.EventSigner
import com.erv.app.nostr.UnsignedEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Who is signed in, where: what the app needs to know before the server answers. */
@Serializable
internal data class Account(
    val address: String = "",
    val token: String? = null,
    val userId: String = "",
    val username: String = "",
    val displayName: String = "",
    val household: String = "",
    val householdTitle: String = "",
    /** The person said yes to connecting. It stays true after signing out. */
    val connected: Boolean = false,
    /** Address awaiting certificate trust or retry so setup resumes without rescanning. */
    val pendingAddress: String = "",
) {
    val signedIn get() = token != null
    val name get() = displayName.ifEmpty { username }
}

/** What the screen says when it didn't work. */
internal class SignInProblem(message: String) : Exception(message)

/** Where the sign-in is kept. Encrypted in the app. */
internal interface Shelf {
    fun read(): String?
    fun write(value: String)
}

/** The server's address, the signed-in person, and whose data this phone holds (SCHEMA §9.6). */
internal class Session(
    private val shelf: Shelf,
    private val catalog: Engine.Catalog,
    private val allowHttp: Boolean = false,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val state = MutableStateFlow(shelf.read()?.let { runCatching { json.decodeFromString(Account.serializer(), it) }.getOrNull() } ?: Account())
    val account: StateFlow<Account> = state

    private fun keep(a: Account) { state.value = a; shelf.write(json.encodeToString(Account.serializer(), a)) }

    private fun http(token: String?): Http = Http.parseAddress(state.value.address, allowHttp)?.let { url -> Http(url, { token }) } ?: throw SignInProblem("Enter your server's address first.")

    /** Remember an address across certificate-trust detours or restarts. */
    fun setPendingAddress(origin: String) {
        val parsed = Http.parseAddress(origin, allowHttp)?.toString()?.trimEnd('/') ?: return
        if (state.value.pendingAddress != parsed) keep(state.value.copy(pendingAddress = parsed))
    }

    fun clearPendingAddress() {
        if (state.value.pendingAddress.isNotEmpty()) keep(state.value.copy(pendingAddress = ""))
    }

    /** True if the phone database already holds any user records. */
    suspend fun hasLocalRecords(stores: LocalStores): Boolean =
        stores.sync { db, _ -> db.counts().values.sum() > 0L }

    /** The connection as the signed-in person, or null when there is nobody. */
    fun net(): Http? = state.value.token?.let(::http)

    /** Checks that ERV answers at [typed], and uses it from now on. */
    suspend fun useAddress(typed: String) {
        val url = Http.parseAddress(typed, allowHttp) ?: throw SignInProblem("That isn't an address ERV can use. It looks like https://your-server.local:12345")
        val http = Http(url, { null })
        val health = try { http.send("GET", "/health") as? JsonObject } catch (e: ApiError) { null } catch (e: Unreachable) { if (e.reason == Unreachable.Reason.NOT_ERV) null else throw e }
        if (health?.str("app") != "erv") throw SignInProblem(ServerSetupMessages.WRONG_APP)
        val was = state.value
        // The sign-in belongs to the old address, and is never shown to a new one.
        keep(
            if (http.origin == was.address) was.copy(pendingAddress = "")
            else was.copy(address = http.origin, token = null, pendingAddress = ""),
        )
    }

    suspend fun signInWithPassword(stores: LocalStores, username: String, password: String) {
        val body = Engine.obj("username" to JsonPrimitive(username.trim().lowercase()), "password" to JsonPrimitive(password), "bearer" to JsonPrimitive(true))
        finish(stores, explained("That username or password is not right.") { http(null).send("POST", "/auth/login", body) })
    }

    suspend fun signInWithNostr(stores: LocalStores, signer: EventSigner) {
        val http = http(null)
        val challenge = (http.send("POST", "/auth/nostr/challenge", Engine.obj("purpose" to JsonPrimitive("sign_in"))) as JsonObject).str("challenge")!!
        val signed = signer.sign(
            UnsignedEvent(signer.publicKey, now(), 27235, listOf(listOf("u", "${http.origin}/api/v1/auth/nostr/verify"), listOf("method", "POST"), listOf("challenge", challenge)), ""),
        )
        val answer = explained("The server didn't accept that signature. Check this phone's clock, then try again.") {
            http.send("POST", "/auth/nostr/verify", Engine.obj("event" to Json.parseToJsonElement(signed.toJson()), "bearer" to JsonPrimitive(true)))
        }
        if ((answer as? JsonObject)?.str("signup_ticket") != null) throw SignInProblem(ServerSetupMessages.INVITED_KEY_WEB_FIRST)
        finish(stores, answer)
    }

    /** How this account and this phone stand to each other. */
    private enum class Whose { NOBODY_YET, SAME, SAME_ON_A_NEW_SERVER, SOMEONE_ELSE }

    private suspend fun whose(stores: LocalStores, userId: String, keys: Set<String>): Whose {
        val (owner, known) = stores.sync { db, _ -> db.fact(OWNER) to db.fact(OWNER_KEYS)?.split(' ').orEmpty() }
        val was = owner ?: state.value.userId.takeIf { state.value.connected } ?: return Whose.NOBODY_YET
        return if (was == userId) Whose.SAME else if (known.any { it.isNotEmpty() && it in keys }) Whose.SAME_ON_A_NEW_SERVER else Whose.SOMEONE_ELSE
    }

    private suspend fun keysOf(http: Http): Set<String> = (http.send("GET", "/me/nostr-keys") as JsonObject).let { o -> o.values.filterIsInstance<kotlinx.serialization.json.JsonArray>().flatten().mapNotNull { (it as? JsonObject)?.str("pubkey") }.toSet() }

    private suspend fun finish(stores: LocalStores, answer: JsonElement?) {
        val token = (answer as? JsonObject)?.str("token") ?: throw SignInProblem("The server didn't finish the sign-in. Try again.")
        val http = http(token)
        val me = http.send("GET", "/me/profile") as JsonObject
        val userId = me.str("id")!!
        val whose = whose(stores, userId, keysOf(http))
        if (whose == Whose.SOMEONE_ELSE) {
            runCatching { http.send("POST", "/auth/logout") }
            throw SignInProblem("This phone holds another person's data, so ERV can't connect it to ${me.str("username")}'s account. Nothing was sent, and nothing on the phone changed.")
        }
        val households = (http.send("GET", "/households") as JsonObject).list("households")
        val home = households.firstOrNull { it.str("slug") == state.value.household } ?: households.firstOrNull() ?: throw SignInProblem("This account isn't in a household on the server yet.")
        keep(
            state.value.copy(
                token = token, userId = userId, username = me.str("username").orEmpty(), displayName = me.str("display_name").orEmpty(),
                household = home.str("slug")!!, householdTitle = home.str("title").orEmpty(), connected = whose == Whose.SAME && state.value.connected,
                pendingAddress = "",
            ),
        )
        // Someone who was connected before just goes on. Everyone else is asked first.
        if (whose == Whose.SAME) connect(stores)
    }

    /** What connecting would do, to be shown before anything is sent. */
    class Offer(val onServer: Map<String, Long>, val onPhone: Map<String, Long>, val newServer: Boolean)

    suspend fun offer(stores: LocalStores): Offer {
        val http = net() ?: throw SignInProblem("Sign in first.")
        val there = (http.send("GET", "/households/${state.value.household}/sync/counts") as JsonObject).obj("counts").orEmpty()
        val newServer = whose(stores, state.value.userId, keysOf(http)) == Whose.SAME_ON_A_NEW_SERVER
        return Offer(there.keys.associateWith { there_ -> JsonObject(there).long(there_) ?: 0 }, stores.sync { db, _ -> db.counts() }, newServer)
    }

    /** The person said yes: this phone's data is theirs, and goes to this server. */
    suspend fun connect(stores: LocalStores) {
        val http = net() ?: throw SignInProblem("Sign in first.")
        val a = state.value
        val keys = keysOf(http)
        val whose = whose(stores, a.userId, keys)
        if (whose == Whose.SOMEONE_ELSE) throw SignInProblem("This phone holds another person's data.")
        fun mark(db: com.erv.app.local.LocalDb) {
            db.setFact(OWNER, a.userId); db.setFact(OWNER_KEYS, keys.joinToString(" ")); db.setFact(HOUSEHOLD, a.household)
        }
        if (whose == Whose.SAME_ON_A_NEW_SERVER) Choices(stores, a.userId, catalog, now).meetNewServer(::mark)
        else stores.sync { db, touched ->
            // Connected before, and the phone's database knows nothing of it: it was damaged, and an older copy is in use.
            if (db.fact(OWNER) == null && a.connected) db.setFact(Engine.RECOVERING, now().toString())
            if (db.fact(OWNER) == null) Catalogs.take(Rows(db, touched, now()), catalog)
            mark(db)
        }
        keep(state.value.copy(connected = true))
    }

    /** Before syncing: a database set aside as damaged left one behind that doesn't know its owner. */
    suspend fun ready(stores: LocalStores): Boolean {
        val a = state.value
        if (!a.signedIn || !a.connected) return false
        val owner = stores.sync { db, _ -> db.fact(OWNER) }
        if (owner == null) connect(stores)
        return owner == null || owner == a.userId
    }

    /** The server no longer knows this sign-in. Everything on the phone stays. */
    fun expired() { keep(state.value.copy(token = null)) }

    /** Everything on the phone stays, and so does whose it is. */
    suspend fun signOut() {
        runCatching { net()?.send("POST", "/auth/logout") }
        keep(state.value.copy(token = null))
    }

    /** The phone starts over: its data is deleted here, and nothing of that is for the server. */
    suspend fun forget(stores: LocalStores) {
        runCatching { net()?.send("POST", "/auth/logout") }
        stores.sync { db, touched ->
            val rows = Rows(db, touched, now())
            for (id in db.sql.query("SELECT id FROM kept_versions") { it.long(0)!! }) rows.forgetKept(id)
            db.sql.exec("DELETE FROM records WHERE state = '${com.erv.app.local.LocalDb.DELETED}'")
            db.sql.exec("UPDATE records SET server_id = NULL, server_json = NULL, note = NULL")
            db.sql.exec("DELETE FROM facts WHERE key LIKE 'sync_%'")
        }
        keep(Account())
    }

    private suspend fun explained(rejected: String, work: suspend () -> JsonElement?): JsonElement? = try {
        work()
    } catch (e: ApiError) {
        throw SignInProblem(
            when (e.status) {
                401 -> rejected
                403 -> NO_ACCOUNT
                429 -> "Too many tries. Wait a minute, then try again."
                else -> "Your server said no (${e.text.ifEmpty { e.status.toString() }})."
            },
        )
    }

    companion object {
        const val OWNER = "sync_owner"
        const val OWNER_KEYS = "sync_owner_keys"
        const val HOUSEHOLD = "sync_household"
        private const val NO_ACCOUNT = "This key has no account on your server. Sign in with the key or password your account was made with."
    }
}

/** Why the server couldn't be reached, for a person. */
internal fun Unreachable.explain(): String = when (reason) {
    Unreachable.Reason.UNTRUSTED_CERTIFICATE -> ServerSetupMessages.UNTRUSTED_CERTIFICATE
    Unreachable.Reason.WRONG_NAME -> ServerSetupMessages.WRONG_NAME
    Unreachable.Reason.NOT_FOUND -> ServerSetupMessages.NOT_FOUND
    Unreachable.Reason.OFFLINE -> ServerSetupMessages.OFFLINE
    Unreachable.Reason.NOT_ERV -> ServerSetupMessages.WRONG_APP
}
