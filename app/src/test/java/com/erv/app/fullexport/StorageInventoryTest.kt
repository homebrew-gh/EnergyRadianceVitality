package com.erv.app.fullexport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Reads the app's own source for every place it stores data and checks each one against
 * [StorageInventory]. Adding a store without listing it there (exported, or left out with a
 * reason) fails this test.
 */
class StorageInventoryTest {

    @Test
    fun every_store_in_the_source_is_on_the_list() {
        val found = scan(sources())
        assertTrue("storage calls this test can't read: ${found.unresolved}", found.unresolved.isEmpty())
        val listed = StorageInventory.stores.map { it.kind to it.name }.toSet()
        assertEquals("stores missing from StorageInventory", emptySet<Any>(), found.stores - listed)
        assertEquals("StorageInventory entries no longer in the source", emptySet<Any>(), listed - found.stores)
        assertTrue("scan found only ${found.stores.size} stores", found.stores.size >= 20)
    }

    @Test
    fun every_entry_has_a_reason_and_no_duplicates() {
        val all = StorageInventory.stores
        assertTrue(all.isNotEmpty())
        assertTrue(all.all { it.note.length > 10 })
        assertEquals(all.size, all.distinctBy { it.kind to it.name }.size)
    }

    @Test
    fun scan_notices_new_stores_of_each_kind() {
        fun one(code: String) = scan(mapOf("New.kt" to code))
        assertEquals(
            setOf(StoreKind.DATASTORE to "erv_new"),
            one("val Context.x by preferencesDataStore(\n    name = \"erv_new\",\n)").stores,
        )
        assertEquals(
            setOf(StoreKind.SHARED_PREFERENCES to "new_prefs"),
            one("const val P = \"new_prefs\"\nval p = context.getSharedPreferences(P, Context.MODE_PRIVATE)").stores,
        )
        assertEquals(
            setOf(StoreKind.FILE to "new.bin"),
            one("val f = File(appContext.filesDir, \"new.bin\")").stores,
        )
        for (code in listOf(
            "Room.databaseBuilder(a, b, \"x\")", "context.openFileOutput(\"x\", 0)", "val d = context.filesDir",
            "DataStoreFactory.create(s)", "val f = File(context.filesDir, someName())", "context.getExternalFilesDir(null)",
            "context.noBackupFilesDir", "PreferenceManager.getDefaultSharedPreferences(c)",
        )) {
            assertTrue("not noticed: $code", one(code).unresolved.isNotEmpty())
        }
    }

    // --- source scan ---

    private class Found(val stores: Set<Pair<StoreKind, String>>, val unresolved: List<String>)

    private fun sources(): Map<String, String> {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        return root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && "fullexport" !in it.path.split(File.separatorChar) }
            .associate { it.relativeTo(root).path to it.readText() }
    }

    private fun scan(files: Map<String, String>): Found {
        val stores = mutableSetOf<Pair<StoreKind, String>>()
        val unresolved = mutableListOf<String>()
        for ((path, raw) in files) {
            val text = raw.lines().filterNot { line ->
                val t = line.trim()
                t.startsWith("import ") || t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
            }.joinToString("\n")
            fun resolve(arg: String): String? {
                val a = arg.trim()
                if (a.startsWith("\"") && a.endsWith("\"") && '$' !in a) return a.trim('"')
                return Regex("""const\s+val\s+${Regex.escape(a)}\s*=\s*"([^"]*)"""").find(text)?.groupValues?.get(1)
            }
            fun each(call: String, kind: (String, String) -> StoreKind, args: Regex) {
                for (m in Regex(call).findAll(text)) {
                    val name = args.matchAt(text, m.range.last + 1)?.groupValues?.get(1)?.let(::resolve)
                    if (name == null) unresolved += "$path: ${text.substring(m.range.first).take(80)}"
                    else stores += kind(name, text) to name
                }
            }
            each("""\bpreferencesDataStore\(""", { _, _ -> StoreKind.DATASTORE }, Regex("""\s*(?:name\s*=\s*)?("[^"]*"|\w+)\s*[,)]"""))
            each("""\bgetSharedPreferences\(""", { _, _ -> StoreKind.SHARED_PREFERENCES }, Regex("""\s*("[^"]*"|\w+)\s*,"""))
            each("""\bEncryptedSharedPreferences\.create\(""", { _, _ -> StoreKind.ENCRYPTED_PREFERENCES }, Regex("""\s*("[^"]*"|\w+)\s*,"""))
            each(
                """\bfilesDir\b""",
                { name, _ ->
                    when {
                        name.startsWith("datastore/") -> StoreKind.DATASTORE
                        Regex("""filesDir,\s*"${Regex.escape(name)}"\)\.apply \{ mkdirs""").containsMatchIn(text) -> StoreKind.DIRECTORY
                        else -> StoreKind.FILE
                    }
                },
                Regex("""\s*,\s*("[^"]*"|\w+)\s*\)"""),
            )
            each("""\bcacheDir\b""", { _, _ -> StoreKind.CACHE_DIRECTORY }, Regex("""\s*,\s*("[^"]*"|\w+)\s*\)"""))
            // Kinds of storage the app doesn't use today. Using one needs a new inventory kind first.
            val unsupported = listOf(
                "Room.", "SQLiteOpenHelper", "openOrCreateDatabase", "openFileOutput", "DataStoreFactory", "dataStoreFile",
                "getExternalFilesDir", "externalCacheDir", "getExternalStorage", "noBackupFilesDir", "getDefaultSharedPreferences",
                "getPreferences(", "MediaStore.", ".getDir(", "codeCacheDir", "MMKV", "createTempFile", "obbDir",
            )
            for (u in unsupported) if (Regex("""(?<!\w)${Regex.escape(u.removePrefix("."))}""").containsMatchIn(text)) unresolved += "$path: $u"
        }
        // "datastore/<name>.preferences_pb" read directly is the same store as preferencesDataStore(name).
        val normalized = stores.map { (kind, name) ->
            kind to if (kind == StoreKind.DATASTORE) name.removePrefix("datastore/").removeSuffix(".preferences_pb") else name
        }.toSet()
        return Found(normalized, unresolved)
    }
}
