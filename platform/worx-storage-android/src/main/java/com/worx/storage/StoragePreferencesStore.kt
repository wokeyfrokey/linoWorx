package com.worx.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.worxStorageDataStore: DataStore<Preferences> by preferencesDataStore(
    name = StoragePreferencesStore.STORE_NAME,
)

/**
 * Snapshot of persisted storage preferences for LinoWorx.
 */
data class StoragePreferences(
    val lastActiveDocPath: String? = null,
    val lastSafTreeUri: String? = null,
    val autoRestoreEnabled: Boolean = true,
    val lastOpenedAtMs: Long = 0L,
)

/**
 * Jetpack `DataStore<Preferences>` wrapper persisting active document metadata and SAF hub URI.
 */
class StoragePreferencesStore(
    private val dataStore: DataStore<Preferences>,
) {
    val preferences: Flow<StoragePreferences> = dataStore.data.map { prefs ->
        StoragePreferences(
            lastActiveDocPath = prefs[KEY_LAST_ACTIVE_DOC_PATH],
            lastSafTreeUri = prefs[KEY_LAST_SAF_TREE_URI],
            autoRestoreEnabled = prefs[KEY_AUTO_RESTORE_ENABLED] ?: true,
            lastOpenedAtMs = prefs[KEY_LAST_OPENED_AT_MS] ?: 0L,
        )
    }

    suspend fun updateLastActiveDoc(
        docPath: String?,
        openedAtMs: Long = System.currentTimeMillis(),
    ) {
        dataStore.edit { prefs ->
            if (docPath.isNullOrBlank()) {
                prefs.remove(KEY_LAST_ACTIVE_DOC_PATH)
            } else {
                prefs[KEY_LAST_ACTIVE_DOC_PATH] = docPath
            }
            prefs[KEY_LAST_OPENED_AT_MS] = openedAtMs
        }
    }

    suspend fun updateLastSafTreeUri(treeUri: String?) {
        dataStore.edit { prefs ->
            if (treeUri.isNullOrBlank()) {
                prefs.remove(KEY_LAST_SAF_TREE_URI)
            } else {
                prefs[KEY_LAST_SAF_TREE_URI] = treeUri
            }
        }
    }

    suspend fun setAutoRestoreEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_AUTO_RESTORE_ENABLED] = enabled
        }
    }

    suspend fun clearLastActiveDoc() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_LAST_ACTIVE_DOC_PATH)
            prefs[KEY_LAST_OPENED_AT_MS] = 0L
        }
    }

    companion object {
        const val STORE_NAME = "worx_storage_preferences"

        val KEY_LAST_ACTIVE_DOC_PATH = stringPreferencesKey("last_active_doc_path")
        val KEY_LAST_SAF_TREE_URI = stringPreferencesKey("last_saf_tree_uri")
        val KEY_AUTO_RESTORE_ENABLED = booleanPreferencesKey("auto_restore_enabled")
        val KEY_LAST_OPENED_AT_MS = longPreferencesKey("last_opened_at_ms")

        fun fromContext(context: Context): StoragePreferencesStore =
            StoragePreferencesStore(context.applicationContext.worxStorageDataStore)
    }
}
