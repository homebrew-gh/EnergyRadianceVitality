package com.erv.app.sync

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Parsed result of a scanned QR code or typed server address. Raw text is never retained. */
internal sealed interface ServerAddressParseResult {
    data class Valid(val origin: String) : ServerAddressParseResult
    data object WireGuardCode : ServerAddressParseResult
    data object NotAnAddress : ServerAddressParseResult
}

internal object ServerSetupMessages {
    const val NOT_AN_ADDRESS =
        "That code isn't a server address. In StartOS, open ERV, choose Interfaces and click QR."
    const val WIREGUARD_CODE =
        "That is the WireGuard code. Scan it in the WireGuard app."
    const val WRONG_APP =
        "Something answered at that address, but it isn't ERV."
    const val UNTRUSTED_CERTIFICATE =
        "This phone doesn't trust your server's certificate yet."
    const val WRONG_NAME =
        "Your server's certificate isn't for this address. Use one of the addresses StartOS lists for ERV."
    const val NOT_FOUND =
        "This phone can't find that address. A .local address works only on your home network. Away from home, use your StartTunnel address."
    const val OFFLINE =
        "Your server didn't answer. Check that ERV is running. Away from home, check that WireGuard is on."
    const val INVITED_KEY_WEB_FIRST =
        "This key has an open invitation, but hasn't finished joining yet. Open ERV in your web browser once to finish joining, then sign in here."
}

internal object ServerAddressParser {
    private const val WIREGUARD_PREFIX = "[Interface]"

    /**
     * Treat scanned QR text as untrusted:
     * - Immediately discard WireGuard configs (anything starting with `[Interface]`).
     * - Accept only a single `https://` address with no whitespace.
     * - Strip path, query, fragment, and embedded credentials down to `https://host[:port]`.
     */
    fun parseQrCode(raw: String): ServerAddressParseResult {
        val text = raw.trim()
        if (text.isEmpty()) return ServerAddressParseResult.NotAnAddress
        if (text.startsWith(WIREGUARD_PREFIX, ignoreCase = true)) {
            return ServerAddressParseResult.WireGuardCode
        }
        if (text.any { it.isWhitespace() }) return ServerAddressParseResult.NotAnAddress
        if (!text.startsWith("https://", ignoreCase = true)) {
            return ServerAddressParseResult.NotAnAddress
        }
        val url = text.toHttpUrlOrNull() ?: return ServerAddressParseResult.NotAnAddress
        if (!url.isHttps || url.host.isBlank()) return ServerAddressParseResult.NotAnAddress
        val origin = url.newBuilder()
            .encodedPath("/")
            .query(null)
            .fragment(null)
            .username("")
            .password("")
            .build()
            .toString()
            .trimEnd('/')
        return ServerAddressParseResult.Valid(origin)
    }

    /** Parse a manually entered server address (`https://` assumed when omitted). */
    fun parseTypedAddress(raw: String, allowHttp: Boolean = false): ServerAddressParseResult {
        val text = raw.trim()
        if (text.isEmpty()) return ServerAddressParseResult.NotAnAddress
        if (text.startsWith(WIREGUARD_PREFIX, ignoreCase = true)) {
            return ServerAddressParseResult.WireGuardCode
        }
        val url = Http.parseAddress(text, allowHttp) ?: return ServerAddressParseResult.NotAnAddress
        return ServerAddressParseResult.Valid(url.toString().trimEnd('/'))
    }
}
