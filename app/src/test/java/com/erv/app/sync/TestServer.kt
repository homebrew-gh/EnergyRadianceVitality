package com.erv.app.sync

import android.content.Context
import android.content.ContextWrapper
import com.erv.app.bodytracker.BodyTrackerRepository
import com.erv.app.cardio.CardioRepository
import com.erv.app.data.UserPreferences
import com.erv.app.local.*
import com.erv.app.weighttraining.WeightRepository
import com.erv.app.workouts.WorkoutRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.time.LocalDate
import java.util.concurrent.TimeUnit

const val TEST_PASSWORD = "a made-up test password"

/**
 * A real ERV server for a test, with a new data folder and made-up people. [golden]: with the
 * made-up phone's export imported. Build it first: `cargo build --locked` in `server/`.
 */
internal class TestServer(golden: Boolean = false, key: String = "ab".repeat(32)) : AutoCloseable {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "shared/test-cases").isDirectory }
    private val bin = File(System.getenv("ERV_BIN") ?: File(root, "server/target/debug/erv").path)
    val data: File = Files.createTempDirectory("erv-android-test-").toFile()
    private val port = ServerSocket(0).use { it.localPort }
    val url = "http://127.0.0.1:$port"
    private var process: Process? = null

    init {
        check(bin.exists()) { "no server at $bin: run cargo build --locked in server/" }
        run("$TEST_PASSWORD\n", "bootstrap", "--username", "sam", "--npub", key, "--password-stdin", "--household", "home", "--title", "Home", "--timezone", "America/New_York")
        if (golden) run("", "import", "--household", "home", "--user", "sam", "--phone", File(root, "server/tests/golden/phone_moved.zip").path)
        start()
    }

    fun run(input: String, vararg args: String): String {
        val p = ProcessBuilder(listOf(bin.path) + args + listOf("--data", data.path)).redirectErrorStream(true).start()
        p.outputStream.use { it.write(input.toByteArray()) }
        val out = p.inputStream.reader().readText()
        check(p.waitFor() == 0) { "${args[0]}: $out" }
        return out
    }

    fun start() {
        process = ProcessBuilder(bin.path, "serve", "--data", data.path, "--listen", "127.0.0.1:$port", "--public-url", url)
            .redirectErrorStream(true).redirectOutput(File(data, "test.log")).start()
        repeat(200) {
            if (runCatching { java.net.Socket("127.0.0.1", port).close() }.isSuccess) return
            Thread.sleep(25)
        }
        error("the server didn't start: " + File(data, "test.log").readText())
    }
    fun stop() { process?.destroy(); process?.waitFor(10, TimeUnit.SECONDS) }

    /** Runs [sql] on the server's own database, for what no route does. */
    fun sql(sql: String) {
        java.sql.DriverManager.getConnection("jdbc:sqlite:${File(data, "erv.db").path}").use { c -> c.createStatement().use { it.executeUpdate(sql) } }
    }

    /** Live records of each type, read from the database: a list route may leave something out. */
    fun count(types: Collection<String>): Map<String, Int> = java.sql.DriverManager.getConnection("jdbc:sqlite:${File(data, "erv.db").path}").use { c ->
        c.createStatement().use { s ->
            types.associateWith { t -> s.executeQuery("SELECT count(*) FROM ${Mapping.PLURAL.getValue(t).replace('-', '_')} WHERE deleted_utc IS NULL").use { it.next(); it.getInt(1) } }
        }
    }

    /** The rows of one app id, deleted ones too, for a failure message. */
    fun rows(table: String, id: String): String = java.sql.DriverManager.getConnection("jdbc:sqlite:${File(data, "erv.db").path}").use { c ->
        c.createStatement().use { s -> s.executeQuery("SELECT id, version, deleted_utc, name FROM $table WHERE external_id = 'client:$id'").use { r -> generateSequence { if (r.next()) (1..4).map { r.getString(it) } else null }.joinToString("\n") } }
    }

    fun signIn(username: String = "sam"): Http = runBlocking {
        val r = Http(url.toHttpUrl(), { null }).send("POST", "/auth/login", obj("username" to username, "password" to TEST_PASSWORD, "bearer" to true)) as JsonObject
        r.str("token")!!.let { t -> Http(url.toHttpUrl(), { t }) }
    }

    override fun close() {
        stop()
        data.deleteRecursively()
    }
}

fun obj(vararg of: Pair<String, Any?>): JsonObject = JsonObject(of.associate { (k, v) ->
    k to when (v) { null -> JsonNull; is JsonElement -> v; is Number -> JsonPrimitive(v); is Boolean -> JsonPrimitive(v); else -> JsonPrimitive(v.toString()) }
})

/** A network that fails when a test says so. */
internal class FaultyNet(private val real: Net) : Net {
    enum class Fault { REFUSE, LOSE_ANSWER, ERROR }
    /** Asked before each request, with its number. */
    var fault: (Int, String, String) -> Fault? = { _, _, _ -> null }
    /** Every request is made twice, as when the network repeats one. */
    var twice = false
    var count = 0
    val log = ArrayList<String>()

    private suspend fun <R> through(method: String, path: String, go: suspend () -> R): R {
        val f = fault(count++, method, path)
        log += "$method ${path.substringBefore('?')}" + (f?.let { " $it" } ?: "")
        when (f) {
            Fault.REFUSE -> throw Unreachable(Unreachable.Reason.OFFLINE)
            Fault.ERROR -> throw ApiError(503, "a made-up fault")
            else -> {}
        }
        val out = go()
        if (f == Fault.LOSE_ANSWER) throw Unreachable(Unreachable.Reason.OFFLINE)
        if (twice) try { return go() } catch (e: ApiError) { return out }
        return out
    }
    override suspend fun send(method: String, path: String, body: JsonElement?) = through(method, path) { real.send(method, path, body) }
    override suspend fun upload(path: String, bytes: ByteArray) = through("UPLOAD", path) { real.upload(path, bytes) }
    override suspend fun download(path: String) = through("DOWNLOAD", path) { real.download(path) }
}

/** One phone: its real storage in [dir], and a connection a test can break. */
internal class TestPhone(private val dir: File, private val real: Net, private val owner: String, var clock: Long = 1_720_000_000L) : AutoCloseable {
    lateinit var stores: LocalStores
    val db get() = stores.db
    val net = FaultyNet(real)
    var today: LocalDate = LocalDate.parse("2024-07-03")

    lateinit var workouts: WorkoutRepository
    lateinit var weights: WeightRepository
    lateinit var cardio: CardioRepository
    lateinit var body: BodyTrackerRepository
    val context: Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = dir
    }
    init { open() }

    private fun open() {
        dir.mkdirs()
        val sql = TestSql(File(dir, "erv_local.db"))
        stores = LocalStores(LocalDb(sql, DetailFiles(File(dir, "details")), now = { clock }), io = Dispatchers.Unconfined)
        ErvData.useInTest(context, stores)
        workouts = WorkoutRepository(context)
        weights = WeightRepository(context)
        cardio = CardioRepository(context, UserPreferences(context))
        body = BodyTrackerRepository(context)
    }

    /** The app was closed, or the phone restarted: only what is on disk is left. */
    fun restart() { db.sql.close(); open() }

    fun engine() = Engine(stores, net, owner, "home", CATALOG, { today }, { clock })
    /** One round. False when the connection was lost in it. */
    fun sync(): Boolean = runBlocking {
        try { engine().round(); true } catch (e: Unreachable) { false } catch (e: ApiError) { if (e.status < 500) throw e else false }
    }

    fun choices() = Choices(stores, owner, CATALOG, { clock })
    /** Rounds until one gets through. */
    fun syncUntilDone(): Int { repeat(20) { if (sync()) return it + 1 }; error("it never got through") }
    /** Recordings and photos here, each checked against the hash it is filed under. */
    fun detail(): List<String> = db.allDetails().filter { it.onPhone && !it.part.startsWith("erv_sync/") }.onEach { d ->
        check(if (d.role == "photo") sha256(db.details.file(d.hash).readBytes()) == d.hash else sha256(db.details.readText(d.hash)!!) == d.hash)
    }.map { "${it.part} ${it.id} ${it.role} ${it.count} ${it.hash} ${it.item}" }.sorted()
    /** Every record here, with all the app knows of it. */
    fun texts(): List<String> = db.sql.query("SELECT part, app_id, date, map_key, json, type FROM records WHERE state NOT IN ('copy', 'built_in', 'deleted_here') AND part NOT LIKE 'erv_sync/%' ORDER BY type, app_id") {
        it.text(5)!! to Placed(it.text(0)!!, it.text(1)!!, it.text(2), it.text(3), it.text(4)!!)
    }.filter { (type, at) -> !CATALOG.has(type, at.id) }.map { (type, at) -> "$type ${at.id} ${at.date} ${JsonObject(Shaper.bodyOf(type, at).filter { (k, v) -> k !in Shaper.STAMPS && !Mapping.blank(k, v) }.toSortedMap())}" }

    fun states(): Map<String, Long> = db.sql.query("SELECT state, count(*) FROM records WHERE state <> 'built_in' GROUP BY state") { it.text(0)!! to it.long(1)!! }.toMap()
    /** What isn't on the server as it is here. */
    fun waiting(): List<String> = db.sql.query("SELECT part || ' ' || app_id || ' ' || state || ' ' || COALESCE(note, '') || ' ' || COALESCE(server_id, '-') || ' ' || ask FROM records WHERE state NOT IN ('same', 'copy', 'built_in')") { it.text(0)!! }

    override fun close() {
        ErvData.clearInTest(context)
        db.sql.close()
    }
}

/** The app's own exercises, which the weight repository puts in its list. */
internal val CATALOG = object : Engine.Catalog {
    private val json = Json { encodeDefaults = true }
    private val exercises = com.erv.app.weighttraining.defaultCatalogExercises().associate { it.id to json.encodeToString(com.erv.app.weighttraining.WeightExercise.serializer(), it) }
    override fun has(type: String, id: String) = type == "exercise" && id in exercises
    override fun builtIn(type: String, id: String) = exercises[id].takeIf { type == "exercise" }
}

internal class MemoryShelf(var value: String? = null) : Shelf {
    override fun read() = value
    override fun write(value: String) { this.value = value }
}
