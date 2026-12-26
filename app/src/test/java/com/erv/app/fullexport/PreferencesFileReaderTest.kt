package com.erv.app.fullexport

import androidx.datastore.preferences.core.*
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.InputStream

class PreferencesFileReaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun read(input: InputStream): Map<String, Any> {
        val out = linkedMapOf<String, Any>()
        readPreferencesFile(input, object : PreferencesFileVisitor {
            override fun scalar(key: String, value: Any) { out[key] = value }
            override fun string(key: String, byteCount: Long, content: InputStream) {
                val bytes = content.readBytes()
                assertEquals(byteCount, bytes.size.toLong())
                out[key] = bytes.toString(Charsets.UTF_8)
            }
        })
        return out
    }

    @Test
    fun reads_every_type_the_real_datastore_writes() {
        val big = "é\"\\\n😀".repeat(40_000)
        val file = writeDataStore(
            tmp.root, "all_types",
            stringPreferencesKey("s") to big, stringPreferencesKey("empty") to "",
            booleanPreferencesKey("t") to true, booleanPreferencesKey("f") to false,
            intPreferencesKey("i") to -7, longPreferencesKey("l") to Long.MIN_VALUE,
            floatPreferencesKey("fl") to 1.5f, doublePreferencesKey("d") to -2.25,
            stringSetPreferencesKey("set") to setOf("a", "b"),
        )
        assertEquals(
            mapOf(
                "s" to big, "empty" to "", "t" to true, "f" to false, "i" to -7, "l" to Long.MIN_VALUE,
                "fl" to 1.5f, "d" to -2.25, "set" to setOf("a", "b"),
            ),
            file.inputStream().use(::read),
        )
    }

    @Test
    fun skips_what_the_visitor_does_not_read() {
        val file = writeDataStore(
            tmp.root, "skip",
            stringPreferencesKey("a") to "x".repeat(100_000), intPreferencesKey("b") to 3,
        )
        val keys = mutableSetOf<String>()
        file.inputStream().use {
            readPreferencesFile(it, object : PreferencesFileVisitor {
                override fun scalar(key: String, value: Any) { keys += key }
                override fun string(key: String, byteCount: Long, content: InputStream) { keys += key }
            })
        }
        assertEquals(setOf("a", "b"), keys)
    }

    @Test
    fun an_empty_file_has_no_values() = assertEquals(emptyMap<String, Any>(), read(ByteArray(0).inputStream()))

    @Test
    fun a_damaged_file_is_an_error_not_a_short_answer() {
        val bytes = writeDataStore(tmp.root, "bad", stringPreferencesKey("a") to "hello world").readBytes()
        assertArrayEquals(bytes, bytes.copyOf())
        for (n in 1 until bytes.size) {
            assertThrows(PreferencesFileException::class.java) { read(bytes.copyOf(n).inputStream()) }
        }
        assertThrows(PreferencesFileException::class.java) { read("not a preferences file".byteInputStream()) }
    }
}
