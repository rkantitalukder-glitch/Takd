package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.Country2Fa
import com.example.model.SavedAccountRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.autoTaskDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "autotask_prefs"
)

class LocalAccountStore(private val context: Context) {

    private object Keys {
        val ACCOUNT_PASSWORD = stringPreferencesKey("account_password")
        val SELECTED_COUNTRY = stringPreferencesKey("selected_country")
        val SAVED_ACCOUNTS_JSON = stringPreferencesKey("saved_accounts_json")
        val TELEGRAM_JOINED_URL = stringPreferencesKey("telegram_joined_url")
        val ACTIVE_LICENSE_KEY = stringPreferencesKey("active_license_key")
        val ACTIVE_LICENSE_AT = stringPreferencesKey("active_license_at")
        val LICENSE_HISTORY_JSON = stringPreferencesKey("license_history_json")
        val MAIL_PROXY_ENABLED = booleanPreferencesKey("mail_proxy_enabled")
    }

    val accountPassword: Flow<String> = context.autoTaskDataStore.data.map { prefs ->
        prefs[Keys.ACCOUNT_PASSWORD] ?: ""
    }

    val selectedCountry: Flow<Country2Fa> = context.autoTaskDataStore.data.map { prefs ->
        Country2Fa.fromCode(prefs[Keys.SELECTED_COUNTRY])
    }

    val joinedTelegramUrl: Flow<String> = context.autoTaskDataStore.data.map { prefs ->
        prefs[Keys.TELEGRAM_JOINED_URL] ?: ""
    }

    val savedAccounts: Flow<List<SavedAccountRecord>> = context.autoTaskDataStore.data.map { prefs ->
        parseAccountsJson(prefs[Keys.SAVED_ACCOUNTS_JSON] ?: "[]")
    }

    val mailProxyEnabled: Flow<Boolean> = context.autoTaskDataStore.data.map { prefs ->
        prefs[Keys.MAIL_PROXY_ENABLED] ?: true
    }

    val activeLicenseRecord: Flow<com.example.license.StoredLicenseRecord> =
        context.autoTaskDataStore.data.map { prefs ->
            val key = prefs[Keys.ACTIVE_LICENSE_KEY] ?: ""
            val activatedAt = prefs[Keys.ACTIVE_LICENSE_AT]?.toLongOrNull() ?: 0L
            val history = parseLicenseHistory(prefs[Keys.LICENSE_HISTORY_JSON] ?: "{}")
            val resolvedAt = if (key.isNotBlank()) {
                history[key] ?: activatedAt
            } else {
                0L
            }
            com.example.license.StoredLicenseRecord(
                key = key,
                activatedAtMs = resolvedAt,
                history = history
            )
        }

    suspend fun savePassword(password: String) {
        context.autoTaskDataStore.edit { prefs ->
            prefs[Keys.ACCOUNT_PASSWORD] = password
        }
    }

    suspend fun saveCountry(country: Country2Fa) {
        context.autoTaskDataStore.edit { prefs ->
            prefs[Keys.SELECTED_COUNTRY] = country.code
        }
    }

    suspend fun markTelegramJoined(normalizedUrl: String) {
        context.autoTaskDataStore.edit { prefs ->
            prefs[Keys.TELEGRAM_JOINED_URL] = normalizedUrl.trim()
        }
    }

    suspend fun saveMailProxyEnabled(enabled: Boolean) {
        context.autoTaskDataStore.edit { prefs ->
            prefs[Keys.MAIL_PROXY_ENABLED] = enabled
        }
    }

    suspend fun saveActivatedLicense(normalizedKey: String, nowMs: Long = System.currentTimeMillis()): Long {
        var resolvedAt = nowMs
        context.autoTaskDataStore.edit { prefs ->
            val history = parseLicenseHistory(prefs[Keys.LICENSE_HISTORY_JSON] ?: "{}").toMutableMap()
            val firstSeen = history[normalizedKey]
            resolvedAt = firstSeen ?: nowMs
            if (firstSeen == null) {
                history[normalizedKey] = resolvedAt
                // Bound stored history to latest 100 entries
                if (history.size > 100) {
                    val oldestKey = history.entries.minByOrNull { it.value }?.key
                    if (oldestKey != null) history.remove(oldestKey)
                }
            }
            prefs[Keys.ACTIVE_LICENSE_KEY] = normalizedKey
            prefs[Keys.ACTIVE_LICENSE_AT] = resolvedAt.toString()
            prefs[Keys.LICENSE_HISTORY_JSON] = encodeLicenseHistory(history)
        }
        return resolvedAt
    }

    suspend fun clearActivatedLicense() {
        context.autoTaskDataStore.edit { prefs ->
            prefs.remove(Keys.ACTIVE_LICENSE_KEY)
            prefs.remove(Keys.ACTIVE_LICENSE_AT)
        }
    }

    suspend fun upsertSavedAccount(record: SavedAccountRecord) {
        context.autoTaskDataStore.edit { prefs ->
            val current = parseAccountsJson(prefs[Keys.SAVED_ACCOUNTS_JSON] ?: "[]").toMutableList()
            val idx = current.indexOfFirst {
                (record.phone.isNotBlank() && it.phone == record.phone) ||
                    (record.email.isNotBlank() && it.email == record.email)
            }
            if (idx >= 0) {
                current[idx] = record
            } else {
                current.add(0, record)
            }
            prefs[Keys.SAVED_ACCOUNTS_JSON] = encodeAccountsJson(current)
        }
    }

    suspend fun clearSavedAccounts() {
        context.autoTaskDataStore.edit { prefs ->
            prefs[Keys.SAVED_ACCOUNTS_JSON] = "[]"
        }
    }

    private fun parseLicenseHistory(raw: String): Map<String, Long> {
        return try {
            val obj = JSONObject(raw)
            buildMap {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optLong(k, 0L)
                    if (v > 0L) put(k, v)
                }
            }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun encodeLicenseHistory(map: Map<String, Long>): String {
        val obj = JSONObject()
        for ((k, v) in map) {
            obj.put(k, v)
        }
        return obj.toString()
    }

    private fun parseAccountsJson(raw: String): List<SavedAccountRecord> {
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(
                        SavedAccountRecord(
                            phone = obj.optString("phone"),
                            password = obj.optString("password"),
                            username = obj.optString("username"),
                            email = obj.optString("email"),
                            country = obj.optString("country", "BD"),
                            dob = obj.optString("dob", "06/15/1999"),
                            twoFactorKey = obj.optString("twoFactorKey", ""),
                            createdAtIso = obj.optString("createdAtIso")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun encodeAccountsJson(list: List<SavedAccountRecord>): String {
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject().apply {
                    put("phone", item.phone)
                    put("password", item.password)
                    put("username", item.username)
                    put("email", item.email)
                    put("country", item.country)
                    put("dob", item.dob)
                    put("twoFactorKey", item.twoFactorKey)
                    put("createdAtIso", item.createdAtIso)
                }
            )
        }
        return arr.toString()
    }
}
