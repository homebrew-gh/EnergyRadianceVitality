package com.erv.app.nostr

/**
 * Publishes a kind **30078** encrypted-to-self event with a single **`d`** tag.
 * Shared by silo sync objects and [RelayPublishOutbox]. The signed event is sent only to
 * [dataRelayUrls] (typically [KeyManager.relayUrlsForKind30078Publish]), not social-only relays.
 */
object EncryptedKind30078Publish {

    suspend fun publish(
        relayPool: RelayPool,
        signer: EventSigner,
        dTag: String,
        plaintextPayload: String,
        dataRelayUrls: List<String>,
    ): Boolean {
        return publishDetailed(relayPool, signer, dTag, plaintextPayload, dataRelayUrls).ok
    }

    suspend fun publishDetailed(
        relayPool: RelayPool,
        signer: EventSigner,
        dTag: String,
        plaintextPayload: String,
        dataRelayUrls: List<String>,
    ): RelayPool.PublishReport {
        require(plaintextPayload.isNotBlank()) {
            "refusing to publish empty kind-30078 payload for $dTag"
        }
        // It is saved on the phone, and the server gets it from there: nothing failed.
        if (PrivateRelays.off) return RelayPool.PublishReport(ok = true, message = "")
        val encrypted = signer.encryptToSelf(plaintextPayload)
        val unsigned = UnsignedEvent(
            pubkey = signer.publicKey,
            createdAt = System.currentTimeMillis() / 1000,
            kind = 30078,
            tags = listOf(listOf("d", dTag)),
            content = encrypted
        )
        val signed = signer.sign(unsigned)
        return relayPool.publishToRelayUrlsDetailed(signed, dataRelayUrls)
    }
}
