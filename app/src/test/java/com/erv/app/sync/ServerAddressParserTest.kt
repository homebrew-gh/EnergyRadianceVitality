package com.erv.app.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerAddressParserTest {

    @Test
    fun qrCode_stripsPathQueryFragmentAndCredentials() {
        val result = ServerAddressParser.parseQrCode(
            "https://user:pass@erv.local:8443/app/workouts?tab=1#top"
        )
        assertEquals(ServerAddressParseResult.Valid("https://erv.local:8443"), result)
    }

    @Test
    fun qrCode_acceptsStandardHttpsOrigin() {
        val result = ServerAddressParser.parseQrCode("  https://abc123.start9.local/  ")
        assertEquals(ServerAddressParseResult.Valid("https://abc123.start9.local"), result)
    }

    @Test
    fun qrCode_discardsWireGuardConfigWithoutKeepingSecret() {
        val secret = "TEST_PRIVATE_KEY_NEVER_LOGGED"
        val wg = "[Interface]\nPrivateKey = $secret\nAddress = 10.0.0.2/32\n"
        val result = ServerAddressParser.parseQrCode(wg)
        assertEquals(ServerAddressParseResult.WireGuardCode, result)
        assertFalse(result.toString().contains(secret))
        assertFalse(ServerSetupMessages.WIREGUARD_CODE.contains(secret))
    }

    @Test
    fun qrCode_wireGuardCheckIsCaseInsensitive() {
        assertEquals(
            ServerAddressParseResult.WireGuardCode,
            ServerAddressParser.parseQrCode("  [interface]\nPrivateKey = abc"),
        )
    }

    @Test
    fun qrCode_rejectsHttpSchemeLessWhitespaceAndGarbage() {
        for (bad in listOf(
            "",
            "   ",
            "http://erv.local:8443",
            "erv.local:8443",
            "https://erv.local https://other.local",
            "https://erv.local\nextra",
            "not a url",
            "bunker://abcdef",
        )) {
            assertEquals("Expected NotAnAddress for: $bad", ServerAddressParseResult.NotAnAddress, ServerAddressParser.parseQrCode(bad))
        }
    }

    @Test
    fun typedAddress_assumesHttpsAndRejectsHttpAndWireGuard() {
        assertEquals(
            ServerAddressParseResult.Valid("https://erv.local:8443"),
            ServerAddressParser.parseTypedAddress("erv.local:8443"),
        )
        assertEquals(
            ServerAddressParseResult.Valid("https://erv.local"),
            ServerAddressParser.parseTypedAddress("https://erv.local/settings"),
        )
        assertEquals(
            ServerAddressParseResult.NotAnAddress,
            ServerAddressParser.parseTypedAddress("http://erv.local"),
        )
        assertEquals(
            ServerAddressParseResult.WireGuardCode,
            ServerAddressParser.parseTypedAddress("[Interface]\nPrivateKey = dummy"),
        )
    }

    @Test
    fun unreachableMessagesMatchSharedWording() {
        assertEquals(
            "This phone doesn't trust your server's certificate yet.",
            Unreachable(Unreachable.Reason.UNTRUSTED_CERTIFICATE).explain(),
        )
        assertEquals(
            "Your server's certificate isn't for this address. Use one of the addresses StartOS lists for ERV.",
            Unreachable(Unreachable.Reason.WRONG_NAME).explain(),
        )
        assertEquals(
            "This phone can't find that address. A .local address works only on your home network. Away from home, use your StartTunnel address.",
            Unreachable(Unreachable.Reason.NOT_FOUND).explain(),
        )
        assertEquals(
            "Your server didn't answer. Check that ERV is running. Away from home, check that WireGuard is on.",
            Unreachable(Unreachable.Reason.OFFLINE).explain(),
        )
        assertEquals(
            "Something answered at that address, but it isn't ERV.",
            Unreachable(Unreachable.Reason.NOT_ERV).explain(),
        )
        assertTrue(Unreachable(Unreachable.Reason.NOT_ERV).explain().contains("isn't ERV"))
    }
}
