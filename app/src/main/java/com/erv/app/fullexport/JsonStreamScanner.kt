package com.erv.app.fullexport

import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneOffset

/**
 * Something to count or collect at a path such as `logs[].sessions[].gpsTrack.points[]`:
 * `[]` is every element of an array, `*` every value of an object, and an empty path the root.
 * JSON null never counts.
 */
sealed class JsonMetric {
    abstract val path: String

    /** How many values sit at the path. */
    data class Count(override val path: String, val name: String) : JsonMetric()

    /** How many arrays at the path have at least one element. */
    data class NonEmpty(override val path: String, val name: String) : JsonMetric()

    /** First and last `YYYY-MM-DD` string at the path. */
    data class Day(override val path: String, val name: String) : JsonMetric()

    /** Like [Day], from epoch seconds, as UTC days. */
    data class EpochSeconds(override val path: String, val name: String) : JsonMetric()

    /** Every string at the path. */
    data class Collect(override val path: String, val name: String) : JsonMetric()
}

data class DateSpan(val first: String, val last: String)

data class JsonScanResult(
    val valid: Boolean,
    val counts: Map<String, Long>,
    val spans: Map<String, DateSpan>,
    val collected: Map<String, List<String>>,
)

/** Checks JSON and applies [JsonMetric]s while its bytes stream past, keeping only what they need. */
class JsonStreamScanner(metrics: List<JsonMetric>) {

    private class Node {
        val children = HashMap<String, Node>()
        var any: Node? = null
        var element: Node? = null
        val metrics = ArrayList<JsonMetric>()
        val wantsText get() = metrics.any { it is JsonMetric.Day || it is JsonMetric.Collect }
    }

    private enum class Expect { VALUE, VALUE_OR_CLOSE, KEY, KEY_OR_CLOSE, COLON, COMMA_OR_CLOSE, END }

    private val root = Node()
    private val counts = LinkedHashMap<String, Long>()
    private val spans = LinkedHashMap<String, DateSpan>()
    private val collected = LinkedHashMap<String, MutableList<String>>()

    private var expect = Expect.VALUE
    private var broken = false

    private var depth = 0
    private var isObject = BooleanArray(16)
    private var containers = arrayOfNulls<Node>(16)
    /** Node of the value that comes next, when any metric reaches it. */
    private var node: Node? = root

    private var inString = false
    private var stringIsKey = false
    private var capture = false
    private var escape = false
    private var unicodeLeft = 0
    private val text = ByteArrayOutputStream()

    private var literalLength = 0
    private val literal = ByteArray(MAX_LITERAL)

    init {
        for (m in metrics) {
            var n = root
            for (part in m.path.split('.')) {
                val name = part.substringBefore("[]")
                if (name == "*") n = n.any ?: Node().also { new -> n.any = new }
                else if (name.isNotEmpty()) n = n.children.getOrPut(name) { Node() }
                repeat((part.length - name.length) / 2) { n = n.element ?: Node().also { new -> n.element = new } }
            }
            n.metrics += m
            when (m) {
                is JsonMetric.Count -> counts[m.name] = 0
                is JsonMetric.NonEmpty -> counts[m.name] = 0
                is JsonMetric.Collect -> collected[m.name] = mutableListOf()
                else -> Unit
            }
        }
    }

    fun write(buf: ByteArray, off: Int, len: Int) {
        if (broken) return
        for (i in off until off + len) {
            step(buf[i].toInt() and 0xFF)
            if (broken) return
        }
    }

    fun finish(): JsonScanResult {
        if (!broken && literalLength > 0) endLiteral()
        return JsonScanResult(
            valid = !broken && !inString && depth == 0 && expect == Expect.END,
            counts = counts, spans = spans, collected = collected,
        )
    }

    private fun step(c: Int) {
        if (inString) return stringByte(c)
        if (literalLength > 0) {
            if (isLiteral(c)) {
                if (literalLength == MAX_LITERAL) broken = true else literal[literalLength++] = c.toByte()
                return
            }
            endLiteral()
            if (broken) return
        }
        when (c) {
            ' '.code, '\n'.code, '\r'.code, '\t'.code -> Unit
            '"'.code -> when (expect) {
                Expect.KEY, Expect.KEY_OR_CLOSE -> startString(key = true, wanted = containers[depth - 1] != null)
                Expect.VALUE, Expect.VALUE_OR_CLOSE -> {
                    startValue()
                    startString(key = false, wanted = node?.wantsText == true)
                }
                else -> broken = true
            }
            '{'.code -> open(asObject = true)
            '['.code -> open(asObject = false)
            '}'.code -> close(asObject = true)
            ']'.code -> close(asObject = false)
            ':'.code -> if (expect == Expect.COLON) expect = Expect.VALUE else broken = true
            ','.code -> when {
                expect != Expect.COMMA_OR_CLOSE -> broken = true
                isObject[depth - 1] -> expect = Expect.KEY
                else -> { expect = Expect.VALUE; node = containers[depth - 1]?.element }
            }
            else -> if (isLiteral(c) && (expect == Expect.VALUE || expect == Expect.VALUE_OR_CLOSE)) {
                literal[literalLength++] = c.toByte()
            } else {
                broken = true
            }
        }
    }

    /** Called when a non-null value begins; [node] is that value's node. */
    private fun startValue() {
        if (expect == Expect.VALUE_OR_CLOSE) firstElement()
        node?.metrics?.forEach { if (it is JsonMetric.Count) add(it.name) }
    }

    private fun firstElement() {
        containers[depth - 1]?.metrics?.forEach { if (it is JsonMetric.NonEmpty) add(it.name) }
    }

    private fun add(name: String) {
        counts[name] = (counts[name] ?: 0) + 1
    }

    private fun endValue() {
        expect = if (depth == 0) Expect.END else Expect.COMMA_OR_CLOSE
    }

    private fun open(asObject: Boolean) {
        if (expect != Expect.VALUE && expect != Expect.VALUE_OR_CLOSE) { broken = true; return }
        startValue()
        if (depth == isObject.size) {
            isObject = isObject.copyOf(depth * 2)
            containers = containers.copyOf(depth * 2)
        }
        isObject[depth] = asObject
        containers[depth] = node
        depth++
        if (asObject) {
            expect = Expect.KEY_OR_CLOSE
        } else {
            expect = Expect.VALUE_OR_CLOSE
            node = node?.element
        }
    }

    private fun close(asObject: Boolean) {
        val emptyOk = if (asObject) Expect.KEY_OR_CLOSE else Expect.VALUE_OR_CLOSE
        if (depth == 0 || isObject[depth - 1] != asObject || (expect != Expect.COMMA_OR_CLOSE && expect != emptyOk)) {
            broken = true
            return
        }
        depth--
        endValue()
    }

    private fun startString(key: Boolean, wanted: Boolean) {
        inString = true
        stringIsKey = key
        capture = wanted
        text.reset()
    }

    private fun stringByte(c: Int) {
        when {
            unicodeLeft > 0 -> if (Character.digit(c, 16) < 0) { broken = true; return } else unicodeLeft--
            escape -> {
                escape = false
                if (c == 'u'.code) unicodeLeft = 4 else if (ESCAPES.indexOf(c.toChar()) < 0) { broken = true; return }
            }
            c == '\\'.code -> escape = true
            c == '"'.code -> return endString()
            c < 0x20 -> { broken = true; return }
        }
        if (capture) {
            if (text.size() < MAX_TEXT) text.write(c) else capture = false
        }
    }

    private fun endString() {
        inString = false
        val value = if (capture) unescape(text.toString("UTF-8")) else null
        if (stringIsKey) {
            val parent = containers[depth - 1]
            node = if (value == null) null else parent?.children?.get(value) ?: parent?.any
            expect = Expect.COLON
            return
        }
        if (value != null) {
            node?.metrics?.forEach {
                if (it is JsonMetric.Day && DAY.matches(value)) widen(it.name, value)
                if (it is JsonMetric.Collect) collected.getValue(it.name) += value
            }
        }
        endValue()
    }

    private fun endLiteral() {
        val n = literalLength
        literalLength = 0
        val word = when (literal[0].toInt().toChar()) {
            't' -> "true"
            'f' -> "false"
            'n' -> "null"
            else -> null
        }
        if (word != null) {
            if (n != word.length || word.indices.any { literal[it].toInt() != word[it].code }) { broken = true; return }
        } else if (!isNumber(n)) {
            broken = true
            return
        }
        if (word == "null") {
            if (expect == Expect.VALUE_OR_CLOSE) firstElement()
        } else {
            startValue()
            node?.metrics?.forEach {
                if (it is JsonMetric.EpochSeconds && word == null) {
                    val seconds = String(literal, 0, n, Charsets.US_ASCII).toDouble().toLong()
                    if (seconds in 1..MAX_EPOCH) {
                        widen(it.name, Instant.ofEpochSecond(seconds).atZone(ZoneOffset.UTC).toLocalDate().toString())
                    }
                }
            }
        }
        endValue()
    }

    private fun isNumber(n: Int): Boolean {
        var i = 0
        fun digits(): Boolean {
            val from = i
            while (i < n && literal[i] in DIGIT_0..DIGIT_9) i++
            return i > from
        }
        if (literal[i] == '-'.code.toByte()) i++
        val start = i
        if (!digits() || (literal[start] == DIGIT_0 && i - start > 1)) return false
        if (i < n && literal[i] == '.'.code.toByte()) { i++; if (!digits()) return false }
        if (i < n && (literal[i] == 'e'.code.toByte() || literal[i] == 'E'.code.toByte())) {
            i++
            if (i < n && (literal[i] == '+'.code.toByte() || literal[i] == '-'.code.toByte())) i++
            if (!digits()) return false
        }
        return i == n
    }

    private fun widen(name: String, day: String) {
        val old = spans[name]
        spans[name] = if (old == null) DateSpan(day, day) else DateSpan(minOf(old.first, day), maxOf(old.last, day))
    }

    private fun unescape(s: String): String {
        if ('\\' !in s) return s
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            if (s[i] != '\\') { out.append(s[i++]); continue }
            when (val e = s[i + 1]) {
                'u' -> { out.append(s.substring(i + 2, i + 6).toInt(16).toChar()); i += 4 }
                'n' -> out.append('\n')
                't' -> out.append('\t')
                'r' -> out.append('\r')
                'b' -> out.append('\b')
                'f' -> out.append('\u000C')
                else -> out.append(e)
            }
            i += 2
        }
        return out.toString()
    }

    private fun isLiteral(c: Int): Boolean =
        c in '0'.code..'9'.code || c in 'a'.code..'z'.code || c == '-'.code || c == '+'.code || c == '.'.code || c == 'E'.code

    private companion object {
        const val MAX_LITERAL = 64
        const val MAX_TEXT = 4096
        const val MAX_EPOCH = 253_402_300_799L
        const val ESCAPES = "\"\\/bfnrt"
        const val DIGIT_0: Byte = 48
        const val DIGIT_9: Byte = 57
        val DAY = Regex("""\d{4}-\d{2}-\d{2}""")
    }
}
