package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/**
 * A routine that runs on arriving somewhere: within [radiusM] of a place, its [prompt] goes to the
 * Main thread. The place stays on the phone; only the prompt is sent.
 */
@Serializable
data class Arrival(
  val id: String,
  val name: String,
  val lat: Double,
  val lon: Double,
  val radiusM: Int,
  val prompt: String,
  val enabled: Boolean = true,
  /** When it last sent its prompt, in ms; arriving again within [COOLDOWN_MS] sends nothing. */
  val lastFiredAt: Long? = null,
) {
  fun due(now: Long): Boolean = enabled && (lastFiredAt == null || now - lastFiredAt >= COOLDOWN_MS)

  companion object {
    const val COOLDOWN_MS = 60 * 60 * 1000L
    val RADII = listOf(100, 250, 500)
    const val MAX_PROMPT = 2000
  }
}

/** The arrivals, in a file on the phone: [onChange] runs after each change, to set the alerts again. */
class ArrivalStore(private val file: File?, private val onChange: (List<Arrival>) -> Unit = {}) {
  private val mutex = Mutex()
  private val _items = MutableStateFlow(load())
  val items: StateFlow<List<Arrival>> = _items.asStateFlow()

  private fun load(): List<Arrival> = try {
    file?.takeIf { it.exists() }?.readText()?.let { GatewayJson.decodeFromString(ListSerializer(Arrival.serializer()), it) }.orEmpty()
  } catch (e: Exception) {
    emptyList()
  }

  private suspend fun save(items: List<Arrival>, notify: Boolean = true) {
    _items.value = items
    file?.let { f ->
      withContext(Dispatchers.IO) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(GatewayJson.encodeToString(ListSerializer(Arrival.serializer()), items))
        tmp.renameTo(f)
      }
    }
    if (notify) onChange(items)
  }

  suspend fun add(name: String, lat: Double, lon: Double, radiusM: Int, prompt: String): Arrival {
    val a = Arrival("arr_" + UUID.randomUUID().toString().replace("-", "").take(16), name.trim(), lat, lon, radiusM, prompt.trim().take(Arrival.MAX_PROMPT))
    mutex.withLock { save(_items.value + a) }
    return a
  }

  suspend fun setEnabled(id: String, enabled: Boolean) = mutex.withLock {
    save(_items.value.map { if (it.id == id) it.copy(enabled = enabled) else it })
  }

  suspend fun remove(id: String) = mutex.withLock { save(_items.value.filterNot { it.id == id }) }

  /** Takes [id]'s arrival at [now] if it's due, marking it fired: at most once an hour. */
  suspend fun take(id: String, now: Long): Arrival? = mutex.withLock {
    val a = _items.value.firstOrNull { it.id == id }?.takeIf { it.due(now) } ?: return@withLock null
    save(_items.value.map { if (it.id == id) it.copy(lastFiredAt = now) else it }, notify = false)
    a
  }
}
