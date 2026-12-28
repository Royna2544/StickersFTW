package com.royna.stickersftw.sync

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.syncDataStore by preferencesDataStore(name = "stickers_ftw_sync")

/** Why packs are not in step, for as long as they are not. */
enum class SyncProblem {
    SignInNeeded,
    StorageFull,

    /** The app's Google project is missing something. */
    NotConfigured,
    Offline,
    NeedsNewerApp,

    /** Sync is off because the cloud copy was deleted from another device. */
    TurnedOffElsewhere,
    Unexpected,
}

data class SyncState(
    val isOn: Boolean = false,
    val email: String = "",
    val accountId: String = "",
    val useMobileData: Boolean = false,
    val lastSyncedAtMillis: Long = 0L,
    val cloudBytes: Long = 0L,
    val problem: SyncProblem? = null,
)

class SyncPreferences(private val store: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.syncDataStore)

    private object Keys {
        val IsOn = booleanPreferencesKey("is_on")
        val Email = stringPreferencesKey("email")
        val AccountId = stringPreferencesKey("account_id")
        val UseMobileData = booleanPreferencesKey("use_mobile_data")
        val LastSyncedAt = longPreferencesKey("last_synced_at")
        val CloudBytes = longPreferencesKey("cloud_bytes")
        val Problem = stringPreferencesKey("problem")
    }

    val state: Flow<SyncState> = store.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { preferences ->
            SyncState(
                isOn = preferences[Keys.IsOn] ?: false,
                email = preferences[Keys.Email].orEmpty(),
                accountId = preferences[Keys.AccountId].orEmpty(),
                useMobileData = preferences[Keys.UseMobileData] ?: false,
                lastSyncedAtMillis = preferences[Keys.LastSyncedAt] ?: 0L,
                cloudBytes = preferences[Keys.CloudBytes] ?: 0L,
                problem = preferences[Keys.Problem]?.let { stored ->
                    SyncProblem.entries.firstOrNull { it.name == stored }
                },
            )
        }

    suspend fun current(): SyncState = state.first()

    suspend fun turnOn(account: CloudAccount) {
        store.edit {
            it[Keys.IsOn] = true
            it[Keys.Email] = account.email
            it[Keys.AccountId] = account.id
            it.remove(Keys.Problem)
        }
    }

    /** Keeps the account id: turning sync on for the same account again can
     * then pick up where it stopped. */
    suspend fun turnOff(problem: SyncProblem? = null) {
        store.edit {
            it[Keys.IsOn] = false
            it.remove(Keys.LastSyncedAt)
            it.remove(Keys.CloudBytes)
            if (problem == null) it.remove(Keys.Problem) else it[Keys.Problem] = problem.name
        }
    }

    suspend fun setUseMobileData(allowed: Boolean) {
        store.edit { it[Keys.UseMobileData] = allowed }
    }

    suspend fun synced(atMillis: Long, cloudBytes: Long, problem: SyncProblem?) {
        store.edit {
            it[Keys.LastSyncedAt] = atMillis
            it[Keys.CloudBytes] = cloudBytes
            if (problem == null) it.remove(Keys.Problem) else it[Keys.Problem] = problem.name
        }
    }

    suspend fun setProblem(problem: SyncProblem) {
        store.edit { it[Keys.Problem] = problem.name }
    }
}
