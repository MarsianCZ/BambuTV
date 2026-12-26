package cz.marsian.bambutv.data.configuration

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import cz.marsian.bambutv.CinemaTheme
import java.io.IOException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

internal class AppearancePreferences(context: Context) {
    private val store = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        produceFile = { context.preferencesDataStoreFile("appearance") },
    )

    val theme = store.data.catch { error ->
        if (error is IOException) emit(emptyPreferences()) else throw error
    }.map { CinemaTheme.fromStorage(it[themeKey]) }

    suspend fun select(theme: CinemaTheme) {
        store.edit { it[themeKey] = theme.storageKey }
    }

    private companion object {
        val themeKey = stringPreferencesKey("cinema_theme")
    }
}
