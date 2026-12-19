package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.bridge.StateWrite
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The models the user starred, shown first in the model picker. They live in the bridge's user
 * state, like pins, so every phone has the same stars; a cache shows them offline. A star is
 * "provider/model", the provider's slug and the model's id.
 */
class StarredModels(
  private val remote: suspend () -> StateRemote?,
  private val cache: PinCache,
) {
  private val _starred = MutableStateFlow<Set<String>>(emptySet())
  val starred: StateFlow<Set<String>> = _starred.asStateFlow()

  private val mutex = Mutex()
  private var loaded = false

  /** The cached stars, then the bridge's; once per process unless [force]. */
  suspend fun load(force: Boolean = false) {
    if (loaded && !force) return
    cache.read(INDEX)?.let { text -> _starred.value = runCatching { starsOf(GatewayJson.parseToJsonElement(text)) }.getOrDefault(emptySet()) }
    val r = remote() ?: return
    try {
      show(starsOf(r.get().state[KEY]))
      loaded = true
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      // Offline: the cache stands.
    }
  }

  /** Stars [key], or takes its star away. Returns why it failed, if it did. */
  suspend fun toggle(key: String): String? = mutex.withLock {
    val r = remote() ?: return@withLock "Starring models needs the bridge; pair this phone first."
    try {
      var current = r.get()
      repeat(MAX_TRIES) {
        val old = starsOf(current.state[KEY])
        val next = if (key in old) old - key else (old + key).toList().takeLast(MAX_STARS).toSet()
        val state = JsonObject(current.state + (KEY to JsonArray(next.map(::JsonPrimitive))))
        when (val w = r.put(current.revision, state)) {
          is StateWrite.Saved -> {
            show(next)
            return@withLock null
          }
          is StateWrite.Conflict -> current = w.current
        }
      }
      "Another phone kept changing the stars; try again."
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      "Couldn't reach the bridge."
    }
  }

  private suspend fun show(stars: Set<String>) {
    _starred.value = stars
    cache.write(INDEX, JsonArray(stars.map(::JsonPrimitive)).toString())
  }

  companion object {
    const val KEY = "starred_models"
    const val MAX_STARS = 32
    private const val INDEX = "starred-models"
    private const val MAX_TRIES = 3

    fun key(model: ModelChoice) = "${model.provider}/${model.id}"

    internal fun starsOf(element: kotlinx.serialization.json.JsonElement?): Set<String> =
      (element as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { s -> s.length in 3..256 } }.toSet()
  }
}
