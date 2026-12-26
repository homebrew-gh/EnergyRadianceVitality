package com.erv.app.nostr

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import com.erv.app.fullexport.SecureSettings
import fr.acinq.secp256k1.Secp256k1

/**
 * Manages Nostr key material (nsec), login state, and relay configuration.
 * Private keys are stored in EncryptedSharedPreferences backed by Android Keystore.
 */
class KeyManager(context: Context) {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences

    init {
        val masterKey = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        prefs = EncryptedSharedPreferences.create(
            "erv_secure_prefs",
            masterKey,
            context.applicationContext,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    // --- Stored values ---

    var nsecHex: String?
        get() = prefs.getString(KEY_NSEC, null)
        private set(value) = prefs.edit().putString(KEY_NSEC, value).apply()

    var publicKeyHex: String?
        get() = prefs.getString(KEY_PUBKEY, null)
        private set(value) = prefs.edit().putString(KEY_PUBKEY, value).apply()

    /** Relays used for encrypted activity data (kind 30078). */
    var relayUrls: List<String>
        get() {
            migrateRelayUrlIfNeeded()
            migrateSavedRelayUrlsIfNeeded()
            return getNormalizedRelaySet(KEY_RELAY_URLS)
        }
        private set(value) = putNormalizedRelaySet(KEY_RELAY_URLS, value)

    /** Relays used for public social posts (e.g. kind 1 workout summaries). */
    var socialRelayUrls: List<String>
        get() {
            migrateSavedRelayUrlsIfNeeded()
            return getNormalizedRelaySet(KEY_SOCIAL_RELAY_URLS)
        }
        private set(value) = putNormalizedRelaySet(KEY_SOCIAL_RELAY_URLS, value)

    /** All saved relays, including ones that currently have no assigned role. */
    private var savedRelayUrls: List<String>
        get() {
            migrateRelayUrlIfNeeded()
            migrateSavedRelayUrlsIfNeeded()
            return getNormalizedRelaySet(KEY_SAVED_RELAY_URLS)
        }
        set(value) = putNormalizedRelaySet(KEY_SAVED_RELAY_URLS, value)

    private fun addSavedRelay(url: String) {
        val normalized = RelayUrls.normalize(url) ?: return
        val current = savedRelayUrls.toMutableList()
        if (normalized !in current) {
            current.add(normalized)
            savedRelayUrls = current
        }
    }

    fun addRelay(url: String) {
        val normalized = RelayUrls.normalize(url) ?: return
        addSavedRelay(normalized)
        val current = relayUrls.toMutableList()
        if (normalized !in current) {
            current.add(normalized)
            relayUrls = current
        }
    }

    fun removeRelay(url: String) {
        val normalized = RelayUrls.normalize(url) ?: url
        relayUrls = relayUrls.filter { it != normalized }
    }

    fun addSocialRelay(url: String) {
        val normalized = RelayUrls.normalize(url) ?: return
        addSavedRelay(normalized)
        val current = socialRelayUrls.toMutableList()
        if (normalized !in current) {
            current.add(normalized)
            socialRelayUrls = current
        }
    }

    fun removeSocialRelay(url: String) {
        val normalized = RelayUrls.normalize(url) ?: url
        socialRelayUrls = socialRelayUrls.filter { it != normalized }
    }

    fun removeRelayCompletely(url: String) {
        val normalized = RelayUrls.normalize(url) ?: url
        removeRelay(normalized)
        removeSocialRelay(normalized)
        savedRelayUrls = savedRelayUrls.filter { it != normalized }
    }

    fun replaceRelayConfiguration(dataRelays: List<String>, socialRelays: List<String>) {
        relayUrls = dataRelays
        socialRelayUrls = socialRelays
        savedRelayUrls = relayUrls + socialRelayUrls
    }

    /** All relays (data + social), deduplicated. */
    fun allRelayUrls(): List<String> = savedRelayUrls

    /**
     * Relays that receive kind **30078** (encrypted activity backup).
     * When [relayUrls] is non-empty, only those relays get the ciphertext (social-only relays do not).
     * When [relayUrls] is empty, falls back to any relay with an assigned role (data or social).
     */
    fun relayUrlsForKind30078Publish(): List<String> =
        RelayPublishTargets.relayUrlsForKind30078Publish(relayUrls, socialRelayUrls)

    /**
     * Public profile metadata (kind **0**) should reach both data and social relays so other clients
     * can discover it regardless of which relay set they read from.
     */
    fun relayUrlsForKind0Publish(): List<String> =
        RelayPublishTargets.activeRelayUrls(relayUrls, socialRelayUrls)

    /** Relays to open on the [RelayPool] — only URLs the user has configured (never a baked-in public list). */
    fun relayUrlsForPool(): List<String> =
        RelayPublishTargets.activeRelayUrls(relayUrls, socialRelayUrls)

    /** Relays that receive kind **1** public workout shares. Data-only relays never get these notes. */
    fun relayUrlsForKind1Publish(): List<String> =
        RelayPublishTargets.relayUrlsForKind1Publish(socialRelayUrls)

    fun isDataRelay(url: String): Boolean = url in relayUrls
    fun isSocialRelay(url: String): Boolean = url in socialRelayUrls

    private fun migrateRelayUrlIfNeeded() {
        val legacy = prefs.getString(KEY_RELAY_URL_LEGACY, null)
        if (legacy != null) {
            val existing = prefs.getStringSet(KEY_RELAY_URLS, emptySet()) ?: emptySet()
            val normalizedLegacy = RelayUrls.normalize(legacy)
            prefs.edit()
                .putStringSet(KEY_RELAY_URLS, (existing + listOfNotNull(normalizedLegacy)).toSet())
                .remove(KEY_RELAY_URL_LEGACY)
                .apply()
        }
    }

    private fun getNormalizedRelaySet(key: String): List<String> {
        val raw = prefs.getStringSet(key, emptySet()) ?: emptySet()
        val normalized = raw.mapNotNull(RelayUrls::normalize).distinct()
        if (normalized.toSet() != raw) {
            prefs.edit().putStringSet(key, normalized.toSet()).apply()
        }
        return normalized
    }

    private fun putNormalizedRelaySet(key: String, value: List<String>) {
        val normalized = value.mapNotNull(RelayUrls::normalize).distinct()
        prefs.edit().putStringSet(key, normalized.toSet()).apply()
    }

    private fun migrateSavedRelayUrlsIfNeeded() {
        val saved = prefs.getStringSet(KEY_SAVED_RELAY_URLS, null)
        if (saved != null) return
        val merged = (
            (prefs.getStringSet(KEY_RELAY_URLS, emptySet()) ?: emptySet()) +
                (prefs.getStringSet(KEY_SOCIAL_RELAY_URLS, emptySet()) ?: emptySet())
            )
        if (merged.isEmpty()) return
        prefs.edit().putStringSet(KEY_SAVED_RELAY_URLS, merged).apply()
    }

    var loginMethod: String?
        get() = prefs.getString(KEY_LOGIN_METHOD, null)
        private set(value) = prefs.edit().putString(KEY_LOGIN_METHOD, value).apply()

    val isLoggedIn: Boolean
        get() = publicKeyHex != null

    val npub: String?
        get() = publicKeyHex?.let { Bech32.npubEncode(Hex.decode(it)) }

    // --- Login flows ---

    /**
     * Import an nsec (bech32 or raw hex) and derive the public key.
     */
    fun loginWithNsec(nsecInput: String) {
        val privKey = if (nsecInput.startsWith("nsec")) {
            Bech32.nsecDecode(nsecInput)
        } else {
            Hex.decode(nsecInput)
        }
        require(privKey.size == 32) { "Invalid private key length" }
        require(Secp256k1.secKeyVerify(privKey)) { "Invalid private key" }

        val compressed = Secp256k1.pubkeyCreate(privKey)
        val pubHex = Hex.encode(compressed.copyOfRange(1, 33))

        nsecHex = Hex.encode(privKey)
        publicKeyHex = pubHex
        loginMethod = LOGIN_NSEC
    }

    /** Generate a fresh Nostr key pair and store it. Relay setup is a separate onboarding step. */
    fun generateKeys(): String {
        val privKey = secureRandomBytes(32)
        require(Secp256k1.secKeyVerify(privKey)) { "Generated invalid key (astronomically unlikely); try again" }

        val compressed = Secp256k1.pubkeyCreate(privKey)
        val pubHex = Hex.encode(compressed.copyOfRange(1, 33))

        nsecHex = Hex.encode(privKey)
        publicKeyHex = pubHex
        loginMethod = LOGIN_NSEC
        return Bech32.nsecEncode(privKey)
    }

    /**
     * Package name of the NIP-55 signer app (e.g. Amber), saved after initial login.
     * If missing (pre-existing logins), discovered from the package manager on first access.
     */
    val amberPackageName: String?
        get() {
            prefs.getString(KEY_AMBER_PACKAGE, null)?.let { return it }
            if (loginMethod != LOGIN_AMBER) return null
            val discovered = discoverSignerPackage() ?: return null
            prefs.edit().putString(KEY_AMBER_PACKAGE, discovered).apply()
            return discovered
        }

    private fun discoverSignerPackage(): String? {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("nostrsigner:"))
        return appContext.packageManager.queryIntentActivities(intent, 0)
            .firstOrNull()?.activityInfo?.packageName
    }

    /**
     * Store login state after connecting to Amber (NIP-55 signer).
     */
    fun loginWithAmber(pubkeyHex: String, packageName: String) {
        nsecHex = null
        publicKeyHex = pubkeyHex
        loginMethod = LOGIN_AMBER
        prefs.edit().putString(KEY_AMBER_PACKAGE, packageName).apply()
    }

    fun createLocalSigner(): LocalSigner? {
        val hex = nsecHex ?: return null
        return LocalSigner(Hex.decode(hex))
    }

    fun logout() {
        prefs.edit()
            .remove(KEY_NSEC)
            .remove(KEY_PUBKEY)
            .remove(KEY_LOGIN_METHOD)
            .remove(KEY_RELAY_URLS)
            .remove(KEY_SOCIAL_RELAY_URLS)
            .remove(KEY_SAVED_RELAY_URLS)
            .remove(KEY_AMBER_PACKAGE)
            .apply()
    }

    /**
     * What "Export everything" may take from the encrypted store. Reads only; unlike the getters
     * above it never migrates or rewrites a value. Keys not named here are left out by default.
     */
    fun settingsForFullExport(): SecureSettings {
        val exported = setOf(
            KEY_PUBKEY, KEY_LOGIN_METHOD, KEY_AMBER_PACKAGE,
            KEY_RELAY_URL_LEGACY, KEY_RELAY_URLS, KEY_SOCIAL_RELAY_URLS, KEY_SAVED_RELAY_URLS,
        )
        val all = prefs.all
        return SecureSettings(
            values = all.filterKeys { it in exported },
            leftOutKeys = (all.keys - exported).sorted(),
            secrets = listOfNotNull(all[KEY_NSEC] as? String),
        )
    }

    companion object {
        private const val KEY_NSEC = "nsec"
        private const val KEY_PUBKEY = "pubkey"
        private const val KEY_RELAY_URL_LEGACY = "relay_url"
        private const val KEY_RELAY_URLS = "relay_urls"
        private const val KEY_SOCIAL_RELAY_URLS = "social_relay_urls"
        private const val KEY_SAVED_RELAY_URLS = "saved_relay_urls"
        private const val KEY_LOGIN_METHOD = "login_method"
        private const val KEY_AMBER_PACKAGE = "amber_package"

        const val LOGIN_NSEC = "nsec"
        const val LOGIN_AMBER = "amber"
    }
}
