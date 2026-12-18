package io.github.rashkash103.hermes.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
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

  /** The bridge's sign-in method, as JSON (contract AuthMethod). Not secret. */
  suspend fun authMethodJson(): String? = store.data.first()[AUTH_METHOD]

  /** The sign-in credential, sealed by a Keystore key (base64). */
  suspend fun sealedCredential(): String? = store.data.first()[AUTH_CREDENTIAL]

  suspend fun saveSignIn(methodJson: String, sealedCredential: String?) {
    store.edit {
      it[AUTH_METHOD] = methodJson
      if (sealedCredential == null) it.remove(AUTH_CREDENTIAL) else it[AUTH_CREDENTIAL] = sealedCredential
    }
  }

  /** Colour the app from Hermes' skin instead of the wallpaper (Material You). Off by default. */
  val useHermesColors: Flow<Boolean> = store.data.map { it[USE_HERMES_COLORS] ?: false }

  suspend fun setUseHermesColors(on: Boolean) {
    store.edit { it[USE_HERMES_COLORS] = on }
  }

  /** How the working line shows Hermes' thinking phrases ("(⚔) forging..."): its words on, its faces off by default. */
  val thinkingStyle: Flow<ThinkingStyle> =
    store.data.map { ThinkingStyle(words = it[THINKING_WORDS] ?: true, faces = it[THINKING_FACES] ?: false) }

  suspend fun setThinkingWords(on: Boolean) {
    store.edit { it[THINKING_WORDS] = on }
  }

  suspend fun setThinkingFaces(on: Boolean) {
    store.edit { it[THINKING_FACES] = on }
  }

  /** Whether a new thread started outside any folder is filed into the folder Hermes picks. On by default. */
  val autoFile: Flow<Boolean> = store.data.map { it[AUTO_FILE] ?: true }

  suspend fun setAutoFile(on: Boolean) {
    store.edit { it[AUTO_FILE] = on }
  }

  /** The last skin Hermes sent, so its colours are there before the gateway connects. */
  val cachedSkin: Flow<HermesSkin?> = store.data.map { p -> p[SKIN]?.let(HermesSkin::decode) }

  suspend fun cacheSkin(skin: HermesSkin) {
    store.edit { it[SKIN] = skin.encode() }
  }

  suspend fun setLastSession(id: String) {
    store.edit { it[LAST_SESSION] = id }
  }

  /** Forgets the pairing and everything tied to it. The colour choice belongs to the phone, so it stays. */
  suspend fun clear() {
    store.edit {
      // Display choices belong to the phone, not the pairing.
      val colors = it[USE_HERMES_COLORS]
      val words = it[THINKING_WORDS]
      val faces = it[THINKING_FACES]
      val autoFile = it[AUTO_FILE]
      it.clear()
      if (autoFile != null) it[AUTO_FILE] = autoFile
      if (colors != null) it[USE_HERMES_COLORS] = colors
      if (words != null) it[THINKING_WORDS] = words
      if (faces != null) it[THINKING_FACES] = faces
    }
  }

  private companion object {
    val BRIDGE_URL = stringPreferencesKey("bridge_url")
    val DEVICE_ID = stringPreferencesKey("device_id")
    val LAST_SESSION = stringPreferencesKey("last_session_id")
    val AUTH_METHOD = stringPreferencesKey("auth_method")
    val AUTH_CREDENTIAL = stringPreferencesKey("auth_credential")
    val USE_HERMES_COLORS = booleanPreferencesKey("use_hermes_colors")
    val SKIN = stringPreferencesKey("hermes_skin")
    val THINKING_WORDS = booleanPreferencesKey("thinking_words")
    val THINKING_FACES = booleanPreferencesKey("thinking_faces")
    val AUTO_FILE = booleanPreferencesKey("auto_file")
  }
}
