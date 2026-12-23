package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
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

  /** Whether Hermes may run commands on this phone (PhoneDevice): off until the user turns it on. */
  val deviceMode: Flow<DeviceMode> = store.data.map { DeviceMode.of(it[DEVICE_MODE]) }

  suspend fun setDeviceMode(mode: DeviceMode) {
    store.edit { it[DEVICE_MODE] = mode.wire }
  }

  /** Whether Hermes may use each of the phone's abilities (PhoneTools): asks each time unless the user changes it. */
  fun abilityMode(s: Ability.Setting): Flow<DeviceMode> = store.data.map { it[stringPreferencesKey(s.key)]?.let(DeviceMode::of) ?: DeviceMode.Ask }

  val abilityModes: Flow<Map<Ability.Setting, DeviceMode>> =
    store.data.map { p -> Ability.Setting.entries.associateWith { s -> p[stringPreferencesKey(s.key)]?.let(DeviceMode::of) ?: DeviceMode.Ask } }

  /** The Tasker tasks the user lets Hermes run (Settings > Hermes on this phone > Tasker). */
  val taskerTasks: Flow<List<TaskerTask>> = store.data.map { p ->
    p[TASKER_TASKS]?.let { runCatching { GatewayJson.decodeFromString<List<TaskerTask>>(it) }.getOrNull() }.orEmpty()
  }

  suspend fun setTaskerTasks(tasks: List<TaskerTask>) {
    store.edit { it[TASKER_TASKS] = GatewayJson.encodeToString(tasks.take(MAX_TASKER_TASKS)) }
  }

  suspend fun setAbilityMode(s: Ability.Setting, mode: DeviceMode) {
    store.edit { it[stringPreferencesKey(s.key)] = mode.wire }
  }

  val locationMode: Flow<DeviceMode> get() = abilityMode(Ability.Setting.Location)

  /** This install's id as Hermes' device, made the first time it's asked for. */
  suspend fun phoneDeviceId(): String {
    store.data.first()[PHONE_DEVICE_ID]?.let { return it }
    val made = "android-" + java.util.UUID.randomUUID().toString().replace("-", "").take(20)
    store.edit { if (it[PHONE_DEVICE_ID] == null) it[PHONE_DEVICE_ID] = made }
    return store.data.first()[PHONE_DEVICE_ID] ?: made
  }

  suspend fun setAutoFile(on: Boolean) {
    store.edit { it[AUTO_FILE] = on }
  }

  /** Developer options are on (the app's version tapped seven times in Settings). This phone only. */
  val developerMode: Flow<Boolean> = store.data.map { it[DEVELOPER] ?: false }

  suspend fun setDeveloperMode(on: Boolean) {
    store.edit { it[DEVELOPER] = on }
  }

  /** Whether the app asks GitHub, about once a day, for a newer release of itself. This phone only. */
  val checkUpdates: Flow<Boolean> = store.data.map { it[CHECK_UPDATES] ?: true }

  suspend fun setCheckUpdates(on: Boolean) {
    store.edit { it[CHECK_UPDATES] = on }
  }

  /** Whether a notification says so when Hermes has been out of reach a while. This phone only. */
  val downAlerts: Flow<Boolean> = store.data.map { it[DOWN_ALERTS] ?: true }

  suspend fun setDownAlerts(on: Boolean) {
    store.edit { it[DOWN_ALERTS] = on }
  }

  /** Notices put away for good: the bridge version an older-bridge notice was dismissed for, and the release one was. */
  val dismissedBridge: Flow<String?> = store.data.map { it[DISMISSED_BRIDGE] }
  val dismissedRelease: Flow<String?> = store.data.map { it[DISMISSED_RELEASE] }

  suspend fun dismissBridge(version: String) {
    store.edit { it[DISMISSED_BRIDGE] = version }
  }

  suspend fun dismissRelease(version: String) {
    store.edit { it[DISMISSED_RELEASE] = version }
  }

  /** The release a notification last told of, so each is told once. */
  suspend fun notifiedRelease(): String? = store.data.first()[NOTIFIED_RELEASE]

  suspend fun setNotifiedRelease(version: String) {
    store.edit { it[NOTIFIED_RELEASE] = version }
  }

  /** The last skin Hermes sent, so its colours are there before the gateway connects. */
  val cachedSkin: Flow<HermesSkin?> = store.data.map { p -> p[SKIN]?.let(HermesSkin::decode) }

  suspend fun cacheSkin(skin: HermesSkin) {
    store.edit { it[SKIN] = skin.encode() }
  }

  /** The settings every phone of the user shares, by their name in the bridge's state, with their values here. */
  suspend fun syncedValues(): Map<String, Boolean> {
    val p = store.data.first()
    val hidden = p[HIDDEN_THREADS].orEmpty()
    // A thread shown again is sent as false until the bridge has it, so other phones show it too.
    val shown = p[PENDING_SYNC].orEmpty().filter { it.startsWith(HIDDEN_PREFIX) && it.removePrefix(HIDDEN_PREFIX) !in hidden }
    return SYNCED.mapValues { (_, d) -> p[d.key] ?: d.default } +
      hidden.associate { HIDDEN_PREFIX + it to true } + shown.associateWith { false }
  }

  /** Threads the user hid from the list (still found by search), by session id. Synced like a setting. */
  val hiddenThreads: Flow<Set<String>> = store.data.map { it[HIDDEN_THREADS].orEmpty() }

  /** Hides or shows thread [id] here; then [SettingsSync.changed] with [hiddenName] sends it. */
  suspend fun setHidden(id: String, hidden: Boolean) {
    store.edit { p -> p[HIDDEN_THREADS] = p[HIDDEN_THREADS].orEmpty().let { if (hidden) it + id else it - id } }
  }

  /** Takes another phone's values. Unknown names are ignored. */
  suspend fun applySynced(values: Map<String, Boolean>) {
    store.edit { p ->
      values.forEach { (name, v) -> SYNCED[name]?.let { p[it.key] = v } }
      val hidden = values.filterKeys { it.startsWith(HIDDEN_PREFIX) }.mapKeys { it.key.removePrefix(HIDDEN_PREFIX) }
      if (hidden.isNotEmpty()) {
        p[HIDDEN_THREADS] = p[HIDDEN_THREADS].orEmpty() + hidden.filterValues { it }.keys - hidden.filterValues { !it }.keys
      }
    }
  }

  /** Synced settings changed here and not yet sent. */
  suspend fun pendingSync(): Set<String> = store.data.first()[PENDING_SYNC].orEmpty()

  suspend fun markPending(name: String) {
    store.edit { it[PENDING_SYNC] = it[PENDING_SYNC].orEmpty() + name }
  }

  /** Drops the pending names whose value is still the one [sent]: one changed again meanwhile stays. */
  suspend fun clearPending(sent: Map<String, Boolean>) {
    store.edit { p ->
      val left = p[PENDING_SYNC].orEmpty().filterNot { name ->
        if (name.startsWith(HIDDEN_PREFIX)) return@filterNot sent[name] == (name.removePrefix(HIDDEN_PREFIX) in p[HIDDEN_THREADS].orEmpty())
        val d = SYNCED[name] ?: return@filterNot true
        sent[name] == (p[d.key] ?: d.default)
      }.toSet()
      if (left.isEmpty()) p.remove(PENDING_SYNC) else p[PENDING_SYNC] = left
    }
  }

  /** The Main thread's session id, as the bridge last named it: a thread opened before the list knows it's Main. */
  val mainSessionId: Flow<String?> = store.data.map { it[MAIN_SESSION] }

  suspend fun setMainSession(id: String) {
    if (store.data.first()[MAIN_SESSION] != id) store.edit { it[MAIN_SESSION] = id }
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

  private class Synced(val key: Preferences.Key<Boolean>, val default: Boolean)

  companion object {
    /** Synced setting names (in the bridge's state) to their key here and default. */
    private val SYNCED by lazy {
      mapOf(
        "hermes_colors" to Synced(USE_HERMES_COLORS, false),
        "thinking_words" to Synced(THINKING_WORDS, true),
        "thinking_faces" to Synced(THINKING_FACES, false),
        "auto_file" to Synced(AUTO_FILE, true),
      )
    }

    private val BRIDGE_URL = stringPreferencesKey("bridge_url")
    private val DEVICE_MODE = stringPreferencesKey("phone_device_mode")
    private val TASKER_TASKS = stringPreferencesKey("tasker_tasks")
    const val MAX_TASKER_TASKS = 100
    private val PHONE_DEVICE_ID = stringPreferencesKey("phone_device_id")
    private val DEVICE_ID = stringPreferencesKey("device_id")
    private val LAST_SESSION = stringPreferencesKey("last_session_id")
    private val MAIN_SESSION = stringPreferencesKey("main_session_id")
    private val AUTH_METHOD = stringPreferencesKey("auth_method")
    private val AUTH_CREDENTIAL = stringPreferencesKey("auth_credential")
    private val USE_HERMES_COLORS = booleanPreferencesKey("use_hermes_colors")
    private val SKIN = stringPreferencesKey("hermes_skin")
    private val THINKING_WORDS = booleanPreferencesKey("thinking_words")
    private val THINKING_FACES = booleanPreferencesKey("thinking_faces")
    private val AUTO_FILE = booleanPreferencesKey("auto_file")
    private val DEVELOPER = booleanPreferencesKey("developer_mode")
    private val CHECK_UPDATES = booleanPreferencesKey("check_updates")
    private val DOWN_ALERTS = booleanPreferencesKey("down_alerts")
    private val DISMISSED_BRIDGE = stringPreferencesKey("dismissed_bridge_behind")
    private val DISMISSED_RELEASE = stringPreferencesKey("dismissed_release")
    private val NOTIFIED_RELEASE = stringPreferencesKey("notified_release")
    private val PENDING_SYNC = stringSetPreferencesKey("pending_sync")
    private val HIDDEN_THREADS = stringSetPreferencesKey("hidden_threads")

    /** A hidden thread's synced name is this and its session id. */
    const val HIDDEN_PREFIX = "hidden."

    fun hiddenName(id: String) = HIDDEN_PREFIX + id
  }
}
