package com.erv.app.local

/** Thrown when text isn't laid out as expected. The caller then keeps the text whole. */
internal class RawJsonException(at: Int) : Exception("not the expected JSON near character $at")

/**
 * Finds the pieces of a JSON text without rebuilding it, so what is stored stays exactly as it was
 * written, and years of samples never become objects just to be moved.
 */
internal object RawJson {
    class Field(val key: String, val start: Int, val end: Int)
    class Span(val start: Int, val end: Int)

    fun fields(s: String, start: Int = 0): List<Field> {
        var i = skipSpace(s, start)
        expect(s, i, '{')
        i = skipSpace(s, i + 1)
        val out = ArrayList<Field>()
        if (at(s, i) == '}') return out
        while (true) {
            val keyEnd = stringEnd(s, i)
            val key = unquote(s.substring(i, keyEnd))
            i = skipSpace(s, keyEnd)
            expect(s, i, ':')
            i = skipSpace(s, i + 1)
            val end = valueEnd(s, i)
            // As the app's own parser does, the last of a repeated key counts.
            out.removeAll { it.key == key }
            out += Field(key, i, end)
            i = skipSpace(s, end)
            when (at(s, i)) {
                ',' -> i = skipSpace(s, i + 1)
                '}' -> return out
                else -> throw RawJsonException(i)
            }
        }
    }

    fun items(s: String, start: Int = 0): List<Span> {
        val out = ArrayList<Span>()
        eachItem(s, start) { from, to -> out += Span(from, to) }
        return out
    }

    fun count(s: String, start: Int = 0): Int {
        var n = 0
        eachItem(s, start) { _, _ -> n++ }
        return n
    }

    private inline fun eachItem(s: String, start: Int, found: (Int, Int) -> Unit) {
        var i = skipSpace(s, start)
        expect(s, i, '[')
        i = skipSpace(s, i + 1)
        if (at(s, i) == ']') return
        while (true) {
            val end = valueEnd(s, i)
            found(i, end)
            i = skipSpace(s, end)
            when (at(s, i)) {
                ',' -> i = skipSpace(s, i + 1)
                ']' -> return
                else -> throw RawJsonException(i)
            }
        }
    }

    /** The end of the value that starts at [start]. */
    fun valueEnd(s: String, start: Int): Int {
        when (at(s, start)) {
            '"' -> return stringEnd(s, start)
            '{', '[' -> {
                var depth = 0
                var i = start
                while (true) {
                    when (at(s, i)) {
                        '"' -> { i = stringEnd(s, i); continue }
                        '{', '[' -> depth++
                        '}', ']' -> if (--depth == 0) return i + 1
                    }
                    i++
                }
            }
            else -> {
                var i = start
                while (i < s.length && s[i] !in ",]} \n\r\t") i++
                if (i == start) throw RawJsonException(i)
                return i
            }
        }
    }

    fun skipSpace(s: String, start: Int): Int {
        var i = start
        while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
        return i
    }

    private fun stringEnd(s: String, start: Int): Int {
        expect(s, start, '"')
        var i = start + 1
        while (true) {
            when (at(s, i)) {
                '\\' -> i += 2
                '"' -> return i + 1
                else -> i++
            }
        }
    }

    fun unquote(quoted: String): String =
        if ('\\' !in quoted) quoted.substring(1, quoted.length - 1)
        else kotlinx.serialization.json.Json.decodeFromString(kotlinx.serialization.serializer<String>(), quoted)

    fun quote(text: String): String = kotlinx.serialization.json.JsonPrimitive(text).toString()

    private fun at(s: String, i: Int): Char = if (i < s.length) s[i] else throw RawJsonException(i)
    private fun expect(s: String, i: Int, c: Char) { if (at(s, i) != c) throw RawJsonException(i) }
}
