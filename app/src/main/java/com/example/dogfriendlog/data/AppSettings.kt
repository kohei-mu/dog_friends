package com.example.dogfriendlog.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

internal enum class ThemeMode { SYSTEM, LIGHT, DARK }
internal data class AppSettings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val maps: Boolean = false,
    val notifications: Boolean = false,
    val showNames: Boolean = false,
)

private val Context.dogPreferences by preferencesDataStore("dog-preferences")

internal class SettingsStore(context: Context) {
    private val store = context.dogPreferences
    private val theme = stringPreferencesKey("theme")
    private val maps = booleanPreferencesKey("maps")
    private val notifications = booleanPreferencesKey("notifications")
    private val showNames = booleanPreferencesKey("show_names")

    val values = store.data.catch {
        if (it is IOException) emit(emptyPreferences()) else throw it
    }.map {
        AppSettings(ThemeMode.entries.find { mode -> mode.name == it[theme] } ?: ThemeMode.SYSTEM,
            it[maps] ?: false, it[notifications] ?: false, it[showNames] ?: false)
    }

    suspend fun theme(value: ThemeMode) { store.edit { it[theme] = value.name } }
    suspend fun maps(value: Boolean) { store.edit { it[maps] = value } }
    suspend fun notifications(value: Boolean) { store.edit { it[notifications] = value } }
    suspend fun showNames(value: Boolean) { store.edit { it[showNames] = value } }
}
