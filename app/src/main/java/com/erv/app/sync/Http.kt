package com.erv.app.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** `/api/v1` at one server address. It trusts what the phone trusts (network_security_config), and nothing else. */
internal class Http(val address: HttpUrl, private val token: () -> String?, private val client: OkHttpClient = CLIENT) : Net {

    /** How the server knows a sign-in comes from its own app and not from another website. */
    val origin: String = address.toString().trimEnd('/')

    override suspend fun send(method: String, path: String, body: JsonElement?): JsonElement? {
        val text = call(method, path, body?.toString()?.toByteArray(), "application/json").decodeToString()
        return if (text.isBlank()) null else parsed(text)
    }

    override suspend fun upload(path: String, bytes: ByteArray): String =
        (parsed(call("POST", path, bytes, "application/octet-stream").decodeToString()) as? JsonObject)?.str("sha256") ?: throw Unreachable(Unreachable.Reason.NOT_ERV)

    override suspend fun download(path: String): ByteArray = call("GET", path, null, null)

    /** Another page may answer: a router's, or StartOS's own. That says nothing about the request. */
    private fun parsed(text: String): JsonElement = try {
        Json.parseToJsonElement(text).also { if (it !is JsonObject) throw Unreachable(Unreachable.Reason.NOT_ERV) }
    } catch (e: kotlinx.serialization.SerializationException) {
        throw Unreachable(Unreachable.Reason.NOT_ERV, e)
    }

    private suspend fun call(method: String, path: String, body: ByteArray?, mime: String?): ByteArray = withContext(Dispatchers.IO) {
        val payload = body ?: if (method == "GET" || method == "DELETE") null else "{}".toByteArray()
        val request = Request.Builder().url("$origin/api/v1$path").header("Accept", "application/json").header("Origin", origin).apply {
            token()?.let { header("Authorization", "Bearer $it") }
            method(method, payload?.toRequestBody((mime ?: "application/json").toMediaType()))
        }.build()
        try {
            client.newCall(request).answer().use { r ->
                val out = r.body?.bytes() ?: ByteArray(0)
                if (!r.isSuccessful) {
                    val text = runCatching { (Json.parseToJsonElement(out.decodeToString()) as JsonObject).str("error") }.getOrNull()
                    // A refusal the server didn't write is someone else's: a proxy, or another service on the address.
                    if (text == null && r.code !in 500..599) throw Unreachable(Unreachable.Reason.NOT_ERV)
                    throw ApiError(r.code, text.orEmpty())
                }
                out
            }
        } catch (e: IOException) {
            throw Unreachable(reasonFor(e), e)
        }
    }

    /** Waits for the answer, and gives the request up when whoever waits is stopped. */
    private suspend fun Call.answer(): Response = suspendCancellableCoroutine { waiting ->
        waiting.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onResponse(call: Call, response: Response) = if (waiting.isActive) waiting.resume(response) else response.close()
            override fun onFailure(call: Call, e: IOException) { if (waiting.isActive) waiting.resumeWithException(e) }
        })
    }

    companion object {
        val CLIENT: OkHttpClient by lazy {
            // A redirect would hand the sign-in to wherever it points.
            OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS)
                .followRedirects(false).followSslRedirects(false).build()
        }

        /** An address as someone types it. `https://` is assumed, and nothing else is accepted. */
        fun parseAddress(typed: String, allowHttp: Boolean = false): HttpUrl? {
            val text = typed.trim().trimEnd('/')
            if (text.isEmpty()) return null
            val url = (if ("://" in text) text else "https://$text").toHttpUrlOrNull() ?: return null
            if (!url.isHttps && !allowHttp) return null
            // Someone may paste the address of a page inside the web app.
            return url.newBuilder().encodedPath("/").query(null).fragment(null).username("").password("").build()
        }

        fun reasonFor(e: Throwable): Unreachable.Reason {
            val causes = generateSequence(e) { it.cause }.take(10).toList()
            return when {
                causes.any { it is SSLPeerUnverifiedException } -> Unreachable.Reason.WRONG_NAME
                causes.any { it is CertPathValidatorException || it is CertificateException } -> Unreachable.Reason.UNTRUSTED_CERTIFICATE
                causes.any { it is SSLException && it.message.orEmpty().contains("trust", ignoreCase = true) } -> Unreachable.Reason.UNTRUSTED_CERTIFICATE
                causes.any { it is UnknownHostException } -> Unreachable.Reason.NOT_FOUND
                else -> Unreachable.Reason.OFFLINE
            }
        }
    }
}
