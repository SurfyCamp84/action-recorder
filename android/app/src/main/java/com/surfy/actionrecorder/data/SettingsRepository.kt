package com.surfy.actionrecorder.data

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

data class AppSettings(
    val serverUrl: String = "",
    val token: String = "",
    val wifiOnly: Boolean = false,
    val segmentMinutes: Int = 5,
    val seedYear: Int = 2026,
    val consentAcknowledged: Boolean = false,
    val onboardingDone: Boolean = false
) {
    val hasServer: Boolean get() = serverUrl.isNotBlank()
    val isConfigured: Boolean get() = serverUrl.isNotBlank() && token.isNotBlank()
}

private val Context.settingsDataStore by preferencesDataStore(name = "action_recorder_settings")

/**
 * Stores the server URL and device token in EncryptedSharedPreferences (Android Keystore).
 * The token is never logged and never written to plain prefs unless the Keystore is broken,
 * in which case we fall back to app-private SharedPreferences so the app stays usable.
 */
class SecureStore(context: Context) {
    private val fallbackPrefs: SharedPreferences =
        context.getSharedPreferences("secure_settings_fallback", Context.MODE_PRIVATE)

    private val prefs: SharedPreferences = runCatching {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "secure_settings",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }.getOrElse { fallbackPrefs }

    private val _values = MutableStateFlow(read())
    val values: Flow<Pair<String, String>> = _values

    val serverUrl: String get() = _values.value.first
    val token: String get() = _values.value.second

    private fun readPrefs(p: SharedPreferences): Pair<String, String> =
        (p.getString(KEY_SERVER_URL, "") ?: "") to (p.getString(KEY_TOKEN, "") ?: "")

    private fun read(): Pair<String, String> {
        val primary = runCatching { readPrefs(prefs) }.getOrNull()
        if (primary != null && (primary.first.isNotBlank() || primary.second.isNotBlank())) return primary
        val fallback = runCatching { readPrefs(fallbackPrefs) }.getOrNull()
        if (fallback != null && (fallback.first.isNotBlank() || fallback.second.isNotBlank())) return fallback
        return primary ?: ("" to "")
    }

    /** Returns false only when neither encrypted nor fallback storage could be written. */
    fun save(serverUrl: String, token: String): Boolean {
        val ok = runCatching {
            prefs.edit()
                .putString(KEY_SERVER_URL, serverUrl)
                .putString(KEY_TOKEN, token)
                .apply()
        }.isSuccess
        if (!ok) {
            // Keystore key was invalidated (OS update/restore): migrate to app-private prefs.
            runCatching { prefs.edit().clear().apply() }
            val fallbackOk = runCatching {
                fallbackPrefs.edit()
                    .putString(KEY_SERVER_URL, serverUrl)
                    .putString(KEY_TOKEN, token)
                    .apply()
            }.isSuccess
            if (!fallbackOk) return false
        }
        _values.value = serverUrl to token
        return true
    }

    private companion object {
        const val KEY_SERVER_URL = "server_url"
        const val KEY_TOKEN = "device_token"
    }
}

class SettingsRepository(context: Context) {
    private val appContext = context.applicationContext
    private val secureStore = SecureStore(appContext)

    private object Keys {
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val SEGMENT_MINUTES = intPreferencesKey("segment_minutes")
        val SEED_YEAR = intPreferencesKey("seed_year")
        val CONSENT_ACK = booleanPreferencesKey("consent_acknowledged")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
    }

    val settings: Flow<AppSettings> = combine(secureStore.values, appContext.settingsDataStore.data) { secure, prefs ->
        AppSettings(
            serverUrl = secure.first,
            token = secure.second,
            wifiOnly = prefs[Keys.WIFI_ONLY] ?: false,
            segmentMinutes = (prefs[Keys.SEGMENT_MINUTES] ?: 5).coerceIn(1, 30),
            seedYear = (prefs[Keys.SEED_YEAR] ?: 2026).coerceIn(2000, 2100),
            consentAcknowledged = prefs[Keys.CONSENT_ACK] ?: false,
            onboardingDone = prefs[Keys.ONBOARDING_DONE] ?: false
        )
    }

    suspend fun snapshot(): AppSettings = settings.first()

    /** Synchronous accessors used by the API client / service. */
    fun serverUrl(): String = secureStore.serverUrl
    fun token(): String = secureStore.token
    fun isConfigured(): Boolean = serverUrl().isNotBlank() && token().isNotBlank()

    suspend fun isWifiOnly(): Boolean =
        appContext.settingsDataStore.data.map { it[Keys.WIFI_ONLY] ?: false }.first()

    suspend fun saveServer(serverUrl: String, token: String): Boolean =
        secureStore.save(normalizeServerUrl(serverUrl), token.trim())

    suspend fun setWifiOnly(enabled: Boolean) {
        appContext.settingsDataStore.edit { it[Keys.WIFI_ONLY] = enabled }
    }

    suspend fun setSegmentMinutes(minutes: Int) {
        appContext.settingsDataStore.edit { it[Keys.SEGMENT_MINUTES] = minutes.coerceIn(1, 30) }
    }

    suspend fun setSeedYear(year: Int) {
        appContext.settingsDataStore.edit { it[Keys.SEED_YEAR] = year.coerceIn(2000, 2100) }
    }

    suspend fun setConsentAcknowledged(acknowledged: Boolean) {
        appContext.settingsDataStore.edit { it[Keys.CONSENT_ACK] = acknowledged }
    }

    suspend fun setOnboardingDone(done: Boolean) {
        appContext.settingsDataStore.edit { it[Keys.ONBOARDING_DONE] = done }
    }

    companion object {
        fun normalizeServerUrl(input: String): String {
            var url = input.trim()
            if (url.isEmpty()) return ""
            if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
                val hostPart = url.substringBefore('/')
                val hostOnly = if (hostPart.startsWith("[")) {
                    hostPart.substringBefore("]").removePrefix("[")
                } else {
                    hostPart.substringBefore(':')
                }
                val isLanHost = hostOnly.equals("localhost", ignoreCase = true) ||
                    hostOnly == "127.0.0.1" ||
                    hostOnly.startsWith("192.168.") ||
                    hostOnly.startsWith("10.") ||
                    Regex("^172\\.(1[6-9]|2[0-9]|3[01])\\.").containsMatchIn(hostOnly) ||
                    !hostOnly.contains('.')
                // Plain HTTP is the default for LAN/private addresses; public hostnames use HTTPS.
                url = (if (isLanHost) "http://" else "https://") + url
            }
            url = url.trimEnd('/')
            if (url.endsWith("/api", ignoreCase = true)) url = url.dropLast(4).trimEnd('/')
            return url
        }
    }
}
