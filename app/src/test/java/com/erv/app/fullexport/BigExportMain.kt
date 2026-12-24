package com.erv.app.fullexport

import java.io.File
import java.io.OutputStream

/** Run by [FullExporterTest] in its own small JVM. */
object BigExportMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val data = File(args[0])
        val files = File(data, "files")
        val point = """{"lat":10.123456,"lon":20.123456,"epochSeconds":1700000000,"altitudeMeters":12.5}"""
        val n = 1_900_000L
        val head = """{"logs":[{"date":"2026-01-01","sessions":[{"id":"x","gpsTrack":{"points":["""
        val tail = """]}}]}]}"""
        val length = head.length + tail.length + n * point.length + (n - 1)
        val pb = File(files, "datastore/erv_cardio.preferences_pb").apply { parentFile!!.mkdirs() }
        pb.outputStream().buffered(1 shl 16).use { o ->
            fun varint(v: Long) { var x = v; while (x >= 128) { o.write((x and 127 or 128).toInt()); x = x ushr 7 }; o.write(x.toInt()) }
            fun size(v: Long): Int { var x = v; var c = 1; while (x >= 128) { c++; x = x ushr 7 }; return c }
            val key = "cardio_state".toByteArray()
            val value = 1 + size(length) + length
            o.write(0x0A); varint(2 + key.size + 1 + size(value) + value)
            o.write(0x0A); varint(key.size.toLong()); o.write(key)
            o.write(0x12); varint(value)
            o.write(0x2A); varint(length)
            o.write(head.toByteArray())
            val b = point.toByteArray()
            for (i in 0 until n) { if (i > 0) o.write(','.code); o.write(b) }
            o.write(tail.toByteArray())
        }
        val source = object : FullExportSource {
            override val app = ExportAppInfo("t", "t", 1)
            override val filesDir = files
            override val sharedPrefsDir = File(data, "shared_prefs")
            override val databasesDir = File(data, "databases")
            override fun sharedPreferences(name: String) = emptyMap<String, Any?>()
            override fun secureSettings() = SecureSettings(emptyMap(), emptyList(), emptyList())
        }
        var written = 0L
        val summary = FullExporter(source).export(object : OutputStream() {
            override fun write(b: Int) { written++ }
            override fun write(b: ByteArray, off: Int, len: Int) { written += len }
        })
        check(summary.complete) { summary.problems }
        check(summary.counts["gps_points"] == n) { summary.counts }
        check(written > 0)
    }
}
