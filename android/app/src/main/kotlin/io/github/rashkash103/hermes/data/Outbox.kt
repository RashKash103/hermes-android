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

/** A message written while Hermes was out of reach, waiting to be sent. */
@Serializable
data class OutboxItem(
  /** Also the message's submission id: sending it twice is still one message. */
  val id: String,
  val sessionId: String,
  val text: String,
  val createdAt: Long,
  /** Why the bridge refused it, when it did; it then stays until the user drops it. */
  val error: String? = null,
)

/**
 * Messages for existing threads written offline. They live in a file, so they survive the app
 * closing, and OutboxWorker sends them through the bridge, oldest first, once the phone is online.
 */
class Outbox(private val file: File?, private val schedule: () -> Unit = {}) {
  private val mutex = Mutex()
  private val _items = MutableStateFlow(load())
  val items: StateFlow<List<OutboxItem>> = _items.asStateFlow()

  private fun load(): List<OutboxItem> = try {
    file?.takeIf { it.exists() }?.readText()?.let { GatewayJson.decodeFromString(ListSerializer(OutboxItem.serializer()), it) }.orEmpty()
  } catch (e: Exception) {
    emptyList()
  }

  private suspend fun save(items: List<OutboxItem>) {
    _items.value = items
    val f = file ?: return
    withContext(Dispatchers.IO) {
      val tmp = File(f.parentFile, f.name + ".tmp")
      tmp.writeText(GatewayJson.encodeToString(ListSerializer(OutboxItem.serializer()), items))
      tmp.renameTo(f)
    }
  }

  /** Queues [text] for [sessionId] and asks for it to be sent when the phone is online. */
  suspend fun add(sessionId: String, text: String, now: Long = System.currentTimeMillis()): OutboxItem {
    val item = OutboxItem("out_" + UUID.randomUUID().toString().replace("-", ""), sessionId, text, now)
    mutex.withLock { save(_items.value + item) }
    schedule()
    return item
  }

  suspend fun sent(id: String) = mutex.withLock { save(_items.value.filterNot { it.id == id }) }

  suspend fun refused(id: String, why: String) = mutex.withLock {
    save(_items.value.map { if (it.id == id) it.copy(error = why) else it })
  }

  /** Drops a message the user no longer wants sent. */
  suspend fun drop(id: String) = sent(id)

  /** Sends a refused message again. */
  suspend fun retry(id: String) {
    mutex.withLock { save(_items.value.map { if (it.id == id) it.copy(error = null) else it }) }
    schedule()
  }

  /** Sends what's waiting now, e.g. when the bridge is reachable again. */
  fun kick() {
    if (waiting().isNotEmpty()) schedule()
  }

  /** What is left to send, oldest first. */
  fun waiting(): List<OutboxItem> = _items.value.filter { it.error == null }

  companion object {
    /** The bridge's limit for one message (threads.MaxMessage), in UTF-8 bytes. */
    const val MAX_BYTES = 16 * 1024

    fun fits(text: String) = text.toByteArray().size <= MAX_BYTES
  }
}
