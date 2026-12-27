package com.erv.app.local

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Recordings and photos, each in a file named by the SHA-256 of its content. Recordings are gzipped;
 * photos are kept as they are. A file is whole or not there: it is written beside its place, put on
 * disk, and then renamed.
 */
class DetailFiles(val dir: File) {
    fun file(hash: String): File = File(dir, hash)
    fun has(hash: String): Boolean = file(hash).length() > 0

    fun writeText(hash: String, text: String) {
        if (has(hash)) return
        write(hash) { out -> GZIPOutputStream(out).apply { write(text.toByteArray()); finish() } }
    }

    fun readText(hash: String): String? = try {
        if (has(hash)) GZIPInputStream(FileInputStream(file(hash))).use { it.readBytes().toString(Charsets.UTF_8) } else null
    } catch (_: IOException) {
        null
    }

    /** Files what the server keeps for [hash], a gzipped recording or a photo. False when it isn't that. */
    @Synchronized
    fun putStored(hash: String, bytes: ByteArray, gzipped: Boolean): Boolean {
        val content = try {
            if (gzipped) GZIPInputStream(bytes.inputStream()).use { it.readBytes() } else bytes
        } catch (_: IOException) {
            return false
        }
        if (sha256(content) != hash) return false
        if (!has(hash)) write(hash) { it.write(bytes) }
        return true
    }

    /** Files [input] and returns its hash. */
    @Synchronized
    fun copyIn(input: InputStream): String {
        dir.mkdirs()
        val temporary = File(dir, "incoming$TEMPORARY")
        val digest = MessageDigest.getInstance("SHA-256")
        FileOutputStream(temporary).use { out ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
                out.write(buffer, 0, n)
            }
            out.fd.sync()
        }
        val hash = digest.digest().hex()
        if (has(hash)) temporary.delete() else rename(temporary, hash)
        return hash
    }

    fun keepOnly(hashes: Set<String>) {
        dir.listFiles()?.forEach { if (it.name !in hashes) it.delete() }
    }

    private fun write(hash: String, content: (OutputStream) -> Unit) {
        dir.mkdirs()
        val temporary = File(dir, hash + TEMPORARY)
        FileOutputStream(temporary).use { out ->
            content(out)
            out.flush()
            out.fd.sync()
        }
        rename(temporary, hash)
    }

    private fun rename(from: File, hash: String) {
        if (!from.renameTo(file(hash))) throw IOException("could not file a recording")
    }

    private companion object { const val TEMPORARY = ".part" }
}
