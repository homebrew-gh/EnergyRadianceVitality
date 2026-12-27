package com.erv.app.nostr

/**
 * Whether the person's own data still goes to and comes from relays and Blossom. It stops for good
 * once ERV is connected to a server (SCHEMA §8), also while signed out or offline: what the server
 * has next is sent to the server. Sharing publicly doesn't ask here.
 */
object PrivateRelays {
    @Volatile var off: Boolean = false

    /** The kind of event that holds the person's own data. */
    const val KIND = 30078
}
