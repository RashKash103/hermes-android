package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.bridge.StateWrite
import io.github.rashkash103.hermes.core.bridge.UserState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject

/** The bridge's per-user state (contract/bridge-api.yaml, /v1/state), for the paired phone. */
interface StateRemote {
  suspend fun get(): UserState

  suspend fun put(revision: Long, state: JsonObject): StateWrite
}

/**
 * Keeps the settings in step across the user's phones through the bridge, so a new phone starts
 * with them. A change made here is marked pending and sent on top of the bridge's latest state;
 * when another phone wrote first, it's merged into that and sent again. The first phone to sync
 * (nothing stored yet) sends all of its settings. Offline, pending changes wait for the next sync.
 */
class SettingsSync(
  private val settings: SettingsStore,
  private val scope: CoroutineScope,
  /** The paired phone's view of the state; null when not paired. */
  private val remote: suspend () -> StateRemote?,
) {
  private val mutex = Mutex()

  /** Records that the user changed setting [name] here, and sends it. */
  fun changed(name: String) {
    scope.launch {
      settings.markPending(name)
      sync()
    }
  }

  /** Sends what changed here and takes what changed elsewhere. False when it couldn't reach the bridge. */
  suspend fun sync(): Boolean = mutex.withLock {
    val r = remote() ?: return@withLock false
    try {
      var current = r.get()
      repeat(MAX_TRIES) {
        val local = settings.syncedValues()
        val send = if (current.revision == 0L) local else settings.pendingSync().mapNotNull { n -> local[n]?.let { n to it } }.toMap()
        if (send.isEmpty()) {
          settings.applySynced(settingsOf(current.state))
          return@withLock true
        }
        val merged = withSettings(current.state, send)
        when (val w = r.put(current.revision, merged)) {
          is StateWrite.Saved -> {
            settings.clearPending(send)
            settings.applySynced(settingsOf(merged) - send.keys)
            return@withLock true
          }
          is StateWrite.Conflict -> current = w.current
        }
      }
      false
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      false
    }
  }

  companion object {
    private const val MAX_TRIES = 3
    private const val SETTINGS = "settings"

    internal fun settingsOf(state: JsonObject): Map<String, Boolean> =
      (state[SETTINGS] as? JsonObject).orEmpty().mapNotNull { (k, v) -> (v as? JsonPrimitive)?.booleanOrNull?.let { k to it } }.toMap()

    /** [state] with [values] written into its settings; everything else, unknown keys included, kept. */
    internal fun withSettings(state: JsonObject, values: Map<String, Boolean>): JsonObject {
      val old = (state[SETTINGS] as? JsonObject)?.jsonObject.orEmpty()
      return JsonObject(state + (SETTINGS to JsonObject(old + values.mapValues { JsonPrimitive(it.value) })))
    }
  }
}
