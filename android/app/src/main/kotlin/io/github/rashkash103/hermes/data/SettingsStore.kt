package io.github.rashkash103.hermes.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore("settings")

/** Pairing and small app preferences. Lives in app-private storage. */
class SettingsStore(private val store: DataStore<Preferences>) {
  constructor(context: Context) : this(context.dataStore)

  val credentials: Flow<BridgeCredentials?> = store.data.map { p ->
    val url = p[BRIDGE_URL]
    val device = p[DEVICE_ID]
    if (url != null && device != null) BridgeCredentials(url, device) else null
  }

  val lastSessionId: Flow<String?> = store.data.map { it[LAST_SESSION] }

  suspend fun currentCredentials(): BridgeCredentials? = credentials.first()

  suspend fun savePairing(creds: BridgeCredentials) {
    store.edit {
      it[BRIDGE_URL] = creds.bridgeUrl
      it[DEVICE_ID] = creds.deviceId
    }
  }

  suspend fun setLastSession(id: String) {
    store.edit { it[LAST_SESSION] = id }
  }

  /** Forgets the pairing and everything tied to it. */
  suspend fun clear() {
    store.edit { it.clear() }
  }

  private companion object {
    val BRIDGE_URL = stringPreferencesKey("bridge_url")
    val DEVICE_ID = stringPreferencesKey("device_id")
    val LAST_SESSION = stringPreferencesKey("last_session_id")
  }
}
