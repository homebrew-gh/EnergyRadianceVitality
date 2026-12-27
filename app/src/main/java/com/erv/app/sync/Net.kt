package com.erv.app.sync

import kotlinx.serialization.json.JsonElement

/** The server answered, and it wasn't a yes. [text] is its own fixed wording; it never holds a value. */
internal class ApiError(val status: Int, val text: String) : Exception("$status: $text")

/** No answer: there is no telling whether the request arrived. */
internal class Unreachable(val reason: Reason, cause: Throwable? = null) : Exception(reason.name, cause) {
    enum class Reason { OFFLINE, NOT_FOUND, UNTRUSTED_CERTIFICATE, WRONG_NAME, NOT_ERV }
}

/** Requests to the server. Paths start after `/api/v1`. */
internal interface Net {
    suspend fun send(method: String, path: String, body: JsonElement? = null): JsonElement?
    /** Sends a file and returns the name the server gave it. */
    suspend fun upload(path: String, bytes: ByteArray): String
    suspend fun download(path: String): ByteArray
}
