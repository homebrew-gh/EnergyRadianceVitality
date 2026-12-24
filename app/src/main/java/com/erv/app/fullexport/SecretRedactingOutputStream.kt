package com.erv.app.fullexport

import java.io.OutputStream

/**
 * Passes bytes through and replaces secrets with `[REDACTED]`: the given [secrets] (hex, any case),
 * any `nsec1…` key, the keys of encrypted Blossom files (`keyBase64`), and passwords inside URLs.
 * Everything else is unchanged. Call [finish] at the end; it does not close [out].
 */
class SecretRedactingOutputStream(private val out: OutputStream, secrets: List<String>) : OutputStream() {
    private val secretBytes = secrets.filter { it.length >= 16 }.map { it.lowercase().toByteArray() }.toTypedArray()
    private val found = LinkedHashMap<String, Int>()
    private var buf = ByteArray(BUFFER)
    private var size = 0

    /** What was replaced and how often. Complete after [finish]. */
    val redactions: Map<String, Int> get() = found

    override fun write(b: Int) {
        if (size == buf.size) process(size - LOOK_AHEAD)
        buf[size++] = b.toByte()
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        var from = off
        var left = len
        while (left > 0) {
            if (size == buf.size) process(size - LOOK_AHEAD)
            val n = minOf(left, buf.size - size)
            System.arraycopy(b, from, buf, size, n)
            size += n
            from += n
            left -= n
        }
    }

    fun finish() {
        process(size)
        out.flush()
    }

    /** Handles matches that start before [limit]; the bytes after it are only looked at. */
    private fun process(limit: Int) {
        var emitted = 0
        var i = 0
        while (i < limit) {
            val match = matchAt(i)
            if (match == null) { i++; continue }
            out.write(buf, emitted, match.from - emitted)
            out.write(REDACTED)
            found[match.kind] = (found[match.kind] ?: 0) + 1
            emitted = match.to
            i = match.to
        }
        val upTo = maxOf(limit, emitted)
        out.write(buf, emitted, upTo - emitted)
        System.arraycopy(buf, upTo, buf, 0, size - upTo)
        size -= upTo
    }

    private class Match(val kind: String, val from: Int, val to: Int)

    private fun lower(i: Int): Int {
        val c = buf[i].toInt()
        return if (c in 'A'.code..'Z'.code) c + 32 else c
    }

    private fun startsWith(i: Int, word: ByteArray, anyCase: Boolean): Boolean {
        if (i + word.size > size) return false
        for (k in word.indices) {
            val c = if (anyCase) lower(i + k) else buf[i + k].toInt()
            if (c != word[k].toInt()) return false
        }
        return true
    }

    private fun matchAt(i: Int): Match? {
        for (s in secretBytes) if (startsWith(i, s, anyCase = true)) return Match("nostr_secret_key", i, i + s.size)
        when (buf[i].toInt().toChar()) {
            'n', 'N' -> if (startsWith(i, NSEC, anyCase = true)) {
                val end = i + NSEC.size + NSEC_DATA
                if (end <= size && (i + NSEC.size until end).all { BECH32.indexOf(lower(it).toChar()) >= 0 }) {
                    return Match("nostr_secret_key", i, end)
                }
            }
            'k' -> if (startsWith(i, FILE_KEY, anyCase = false)) {
                var p = i + FILE_KEY.size
                while (p < size && buf[p].toInt().toChar() in "\\\": ") p++
                val from = p
                // The value must be a string, so stop unless a quote came right before it.
                if (buf[p - 1].toInt() != '"'.code) return null
                while (p < size && isBase64(p)) p++
                if (p > from) return Match("file_encryption_key", from, p)
            }
            ':' -> if (i + 2 < size && buf[i + 1].toInt() == '/'.code && buf[i + 2].toInt() == '/'.code) {
                val from = i + 3
                var colon = false
                for (p in from until minOf(size, from + MAX_USER_INFO)) {
                    when (buf[p].toInt().toChar()) {
                        '@' -> return if (colon) Match("url_password", from, p) else null
                        ':' -> colon = true
                        '/', '\\', '"', '?', '#', ' ', ',', '<', '>', '\'', '\n', '\r', '\t' -> return null
                    }
                }
            }
        }
        return null
    }

    private fun isBase64(p: Int): Boolean {
        val c = buf[p].toInt().toChar()
        return c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in "+/=-_" ||
            (c == '\\' && p + 1 < size && buf[p + 1].toInt() == '/'.code)
    }

    private companion object {
        const val BUFFER = 64 * 1024
        const val LOOK_AHEAD = 1024
        const val NSEC_DATA = 58
        const val MAX_USER_INFO = 512
        const val BECH32 = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
        val NSEC = "nsec1".toByteArray()
        val FILE_KEY = "keyBase64".toByteArray()
        val REDACTED = "[REDACTED]".toByteArray()
    }
}
