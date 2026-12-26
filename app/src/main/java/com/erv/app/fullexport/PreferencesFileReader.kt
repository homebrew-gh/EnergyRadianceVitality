package com.erv.app.fullexport

import java.io.IOException
import java.io.InputStream

class PreferencesFileException(message: String) : IOException(message)

interface PreferencesFileVisitor {
    /** [value] is a Boolean, Float, Int, Long, Double or Set<String>. */
    fun scalar(key: String, value: Any)

    /** [content] holds exactly [byteCount] bytes of UTF-8; whatever is left unread is skipped. */
    fun string(key: String, byteCount: Long, content: InputStream)
}

/**
 * Reads a `.preferences_pb` file without loading it whole. DataStore's own reader builds every
 * value as a String, which for years of GPS and heart rate is far more memory than an export needs.
 *
 * The file is a protobuf `map<string, Value>` (field 1), where Value is one of: bool 1, float 2,
 * int32 3, int64 4, string 5, StringSet 6 (repeated string 1), double 7.
 */
fun readPreferencesFile(input: InputStream, visitor: PreferencesFileVisitor) {
    val p = ProtoInput(input)
    while (true) {
        val tag = p.byteOrEnd()
        if (tag < 0) return
        p.expect(tag == 0x0A)
        val entryEnd = p.length().let { it + p.position }
        p.expect(p.byte() == 0x0A)
        val key = p.text()
        p.expect(p.byte() == 0x12)
        val valueLength = p.length()
        val valueEnd = p.position + valueLength
        p.expect(valueEnd == entryEnd)
        when (p.byte()) {
            0x08 -> visitor.scalar(key, p.varint() != 0L)
            0x15 -> visitor.scalar(key, Float.fromBits(p.fixed(4).toInt()))
            0x18 -> visitor.scalar(key, p.varint().toInt())
            0x20 -> visitor.scalar(key, p.varint())
            0x39 -> visitor.scalar(key, Double.fromBits(p.fixed(8)))
            0x2A -> {
                val n = p.length()
                p.expect(p.position + n == valueEnd)
                val content = p.slice(n)
                visitor.string(key, n, content)
                content.drain()
            }
            0x32 -> {
                val setEnd = p.length().let { it + p.position }
                val items = linkedSetOf<String>()
                while (p.position < setEnd) {
                    p.expect(p.byte() == 0x0A)
                    items += p.text()
                }
                visitor.scalar(key, items)
            }
            else -> p.expect(false)
        }
        p.expect(p.position == entryEnd)
    }
}

private fun InputStream.drain() {
    val buf = ByteArray(8192)
    while (read(buf) >= 0) { /* skip */ }
}

private class ProtoInput(private val input: InputStream) {
    var position = 0L
        private set

    fun expect(ok: Boolean) {
        if (!ok) throw PreferencesFileException("not a valid preferences file near byte $position")
    }

    fun byteOrEnd(): Int = input.read().also { if (it >= 0) position++ }

    fun byte(): Int = byteOrEnd().also { if (it < 0) endedEarly() }

    fun varint(): Long {
        var result = 0L
        var shift = 0
        while (shift < 64) {
            val b = byte()
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b < 0x80) return result
            shift += 7
        }
        throw PreferencesFileException("not a valid preferences file near byte $position")
    }

    fun length(): Long = varint().also { expect(it >= 0) }

    /** Little-endian fixed-width bits. */
    fun fixed(bytes: Int): Long {
        var r = 0L
        for (i in 0 until bytes) r = r or (byte().toLong() shl (8 * i))
        return r
    }

    fun text(): String {
        val n = length()
        expect(n <= MAX_SHORT_TEXT)
        return slice(n).readBytes().toString(Charsets.UTF_8)
    }

    fun slice(length: Long): InputStream = object : InputStream() {
        private var left = length

        override fun read(): Int {
            if (left == 0L) return -1
            left--
            return byte()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (left == 0L) return -1
            val n = input.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) endedEarly()
            left -= n
            position += n
            return n
        }
    }

    private fun endedEarly(): Nothing = throw PreferencesFileException("the file ends early, at byte $position")

    private companion object {
        const val MAX_SHORT_TEXT = 1L shl 20
    }
}
