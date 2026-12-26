package com.erv.app.fullexport

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

class SecretRedactingOutputStreamTest {
    // Made up for this test; not a real key.
    private val hex = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff"
    private val nsec = "nsec1" + "q".repeat(58)

    private fun redact(text: String, chunk: Int = Int.MAX_VALUE): Pair<String, Map<String, Int>> {
        val sink = ByteArrayOutputStream()
        val s = SecretRedactingOutputStream(sink, listOf(hex))
        val b = text.toByteArray()
        var i = 0
        while (i < b.size) { val n = minOf(chunk, b.size - i); s.write(b, i, n); i += n }
        s.finish()
        return sink.toString("UTF-8") to s.redactions
    }

    @Test
    fun removes_secrets_wherever_the_chunks_fall() {
        val pad = "x".repeat(70_000)
        val text = """$pad{"a":"$hex","b":"${hex.uppercase()}","c":"my key $nsec!","keyBase64":"QUJD+/==","nonceBase64":"Tk9O"} """ +
            """{"queued":"{\"encryption\":{\"keyBase64\":\"QUJD\"}}","url":"https://me:pw@example.com/x"}$pad"""
        val want = """$pad{"a":"[REDACTED]","b":"[REDACTED]","c":"my key [REDACTED]!","keyBase64":"[REDACTED]","nonceBase64":"Tk9O"} """ +
            """{"queued":"{\"encryption\":{\"keyBase64\":\"[REDACTED]\"}}","url":"https://[REDACTED]@example.com/x"}$pad"""
        for (chunk in listOf(1, 13, 4096, 65_536, Int.MAX_VALUE)) {
            val (got, n) = redact(text, chunk)
            assertEquals(want, got)
            assertEquals(mapOf("nostr_secret_key" to 3, "file_encryption_key" to 2, "url_password" to 1), n)
        }
    }

    @Test
    fun leaves_everything_else_byte_for_byte() {
        val text = """{"note":"nsec1 is short, npub1abc, a@b.c, http://x/y?z@w, 10:30 @gym, https://ex.com:8080/a","é":"😀","keyBase64":null,"k":1.50}"""
        val (got, n) = redact(text, 5)
        assertEquals(text, got)
        assertEquals(emptyMap<String, Int>(), n)
    }
}
