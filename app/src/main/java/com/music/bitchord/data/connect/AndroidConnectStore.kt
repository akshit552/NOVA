package com.music.bitchord.data.connect

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.music.bitchord.auth.EncryptedPrefs
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Persistent Cross Control configuration & credential store on Android.
 *
 * Device identity keys, pairing PIN, paired client tokens, and saved PC tokens
 * live in [EncryptedPrefs]; non-secret preferences live in plain prefs.
 */
object AndroidConnectStore {
    private const val PREFS_NAME = "bitchord_connect_prefs"
    private const val SECRETS_NAME = "bitchord_connect_secrets"
    private const val SECRETS_PLAIN_NAME = "bitchord_connect_secrets_plain"

    private const val KEY_ENABLED = "connect_lan_enabled"
    private const val KEY_AUTO_RECONNECT = "connect_auto_reconnect"
    private const val KEY_AUTO_ROTATE_PIN = "connect_auto_rotate_pin"
    private const val KEY_DEVICE_ID = "connect_device_id"
    private const val KEY_DEVICE_NAME = "connect_device_name"
    private const val KEY_LAST_REMOTE_OUTPUT = "connect_last_remote_output"

    private const val KEY_IDENTITY = "connect_identity_v2"
    private const val KEY_PIN = "connect_pairing_pin"
    private const val KEY_PAIRED_CLIENTS = "connect_paired_clients_v1"
    private const val KEY_SAVED_PCS = "connect_saved_pcs_v1"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var appContext: Context? = null
    private lateinit var prefs: SharedPreferences
    private lateinit var secrets: SharedPreferences

    @Synchronized
    fun init(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        appContext = app
        prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        secrets = EncryptedPrefs.open(app, SECRETS_NAME, SECRETS_PLAIN_NAME)
    }

    fun requireContext(): Context =
        checkNotNull(appContext) { "AndroidConnectStore.init(context) was not called" }

    val isInitialized: Boolean get() = appContext != null

    fun defaultDeviceName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
        return when {
            model.isBlank() -> "Nova Android"
            manufacturer.isNotBlank() && !model.startsWith(manufacturer, ignoreCase = true) ->
                "$manufacturer $model".take(64)
            else -> model.take(64)
        }
    }

    var enabled: Boolean
        get() = if (isInitialized) prefs.getBoolean(KEY_ENABLED, true) else true
        set(value) { if (isInitialized) prefs.edit().putBoolean(KEY_ENABLED, value).apply() }

    var autoReconnect: Boolean
        get() = if (isInitialized) prefs.getBoolean(KEY_AUTO_RECONNECT, true) else true
        set(value) { if (isInitialized) prefs.edit().putBoolean(KEY_AUTO_RECONNECT, value).apply() }

    var autoRotatePin: Boolean
        get() = if (isInitialized) prefs.getBoolean(KEY_AUTO_ROTATE_PIN, true) else true
        set(value) { if (isInitialized) prefs.edit().putBoolean(KEY_AUTO_ROTATE_PIN, value).apply() }

    var lastRemoteOutput: String
        get() = if (isInitialized) prefs.getString(KEY_LAST_REMOTE_OUTPUT, "").orEmpty() else ""
        set(value) { if (isInitialized) prefs.edit().putString(KEY_LAST_REMOTE_OUTPUT, value).apply() }

    fun loadOrCreateDeviceId(): String {
        if (!isInitialized) return UUID.randomUUID().toString()
        val existing = prefs.getString(KEY_DEVICE_ID, "").orEmpty().trim()
        if (existing.isNotEmpty()) return existing
        val created = UUID.randomUUID().toString()
        prefs.edit().putString(KEY_DEVICE_ID, created).apply()
        return created
    }

    fun loadDeviceName(): String {
        if (!isInitialized) return defaultDeviceName()
        return prefs.getString(KEY_DEVICE_NAME, "").orEmpty().trim().ifBlank { defaultDeviceName() }
    }

    fun saveDeviceName(name: String) {
        if (!isInitialized) return
        prefs.edit().putString(KEY_DEVICE_NAME, name.trim().take(64)).apply()
    }

    fun loadOrCreateIdentity(): ConnectCrypto.IdentityKeyPair {
        if (!isInitialized) return ConnectCrypto.IdentityKeyPair.generate()
        val existing = ConnectCrypto.IdentityKeyPair.deserialize(secrets.getString(KEY_IDENTITY, null))
        if (existing != null) return existing
        val created = ConnectCrypto.IdentityKeyPair.generate()
        runCatching { secrets.edit().putString(KEY_IDENTITY, created.serialize()).apply() }
        return created
    }

    fun loadOrCreatePin(): String {
        if (!isInitialized) return ConnectCrypto.generatePin(ConnectProtocol.MIN_PIN_LENGTH)
        val existing = secrets.getString(KEY_PIN, null)
            ?.filter(Char::isDigit)
            ?.takeIf { it.length in ConnectProtocol.MIN_PIN_LENGTH..ConnectProtocol.MAX_PIN_LENGTH }
        if (existing != null) return existing
        val created = ConnectCrypto.generatePin(ConnectProtocol.MIN_PIN_LENGTH)
        savePin(created)
        return created
    }

    fun savePin(pin: String) {
        if (!isInitialized) return
        runCatching { secrets.edit().putString(KEY_PIN, pin).apply() }
    }

    fun loadPairedClients(): List<ConnectPairedClient> {
        if (!isInitialized) return emptyList()
        val raw = secrets.getString(KEY_PAIRED_CLIENTS, null)?.trim().orEmpty()
        if (raw.isEmpty()) return emptyList()
        return runCatching { json.decodeFromString<List<ConnectPairedClient>>(raw) }.getOrDefault(emptyList())
    }

    fun savePairedClients(clients: List<ConnectPairedClient>) {
        if (!isInitialized) return
        runCatching { secrets.edit().putString(KEY_PAIRED_CLIENTS, json.encodeToString(clients)).apply() }
    }

    fun loadSavedPcs(): List<SavedPcDevice> {
        if (!isInitialized) return emptyList()
        val raw = secrets.getString(KEY_SAVED_PCS, null)?.trim().orEmpty()
        if (raw.isEmpty()) return emptyList()
        return runCatching { json.decodeFromString<List<SavedPcDevice>>(raw) }.getOrDefault(emptyList())
    }

    fun saveSavedPcs(pcs: List<SavedPcDevice>) {
        if (!isInitialized) return
        runCatching { secrets.edit().putString(KEY_SAVED_PCS, json.encodeToString(pcs)).apply() }
    }
}
