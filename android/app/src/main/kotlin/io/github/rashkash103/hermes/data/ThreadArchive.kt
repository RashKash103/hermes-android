package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.bool
import io.github.rashkash103.hermes.core.rpc.string
import javax.inject.Inject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A page of archived threads, most recently active first. */
data class ArchivedPage(val threads: List<ThreadSummary>, val more: Boolean)

/**
 * Archiving and deleting threads. Archiving (session.archive) takes a thread out of the list and
 * keeps every message; Hermes' session.list never lists it again, so the archived ones come from the
 * hermes-android plugin (archived_sessions). Deleting (session.delete) is for good, and Hermes
 * refuses it while the thread is still open in a runtime.
 */
class ThreadArchive @Inject constructor(private val gateway: Gateway) {
  suspend fun archive(id: String, archived: Boolean = true) {
    call("session.archive") {
      put("session_id", id)
      put("archived", archived)
    }
  }

  suspend fun delete(id: String) {
    try {
      call("session.delete") { put("session_id", id) }
    } catch (e: RpcException) {
      throw ThreadArchiveException(
        when (e.code) {
          STILL_OPEN -> "Hermes still has that thread open. Try again in a few minutes."
          NOT_FOUND -> "That thread is already gone."
          else -> e.describe()
        },
      )
    }
  }

  suspend fun archived(offset: Int = 0): ArchivedPage {
    val r = try {
      call(LIST_METHOD) {
        put("limit", PAGE)
        put("offset", offset)
      }
    } catch (e: RpcException) {
      throw when {
        e.code == METHOD_NOT_FOUND || e.reason == "unknown_method" -> ThreadArchiveException(NEEDS_PLUGIN)
        e.reason == "method_not_allowed" -> ThreadArchiveException(NEEDS_BRIDGE)
        else -> e
      }
    }
    r.string("error")?.let { throw ThreadArchiveException(it) }
    return ArchivedPage(ThreadListRepository.parse(r), r.bool("more") == true)
  }

  private suspend fun call(method: String, params: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject =
    gateway.call(method, buildJsonObject(params)) as? JsonObject ?: JsonObject(emptyMap())

  companion object {
    const val LIST_METHOD = "plugin.hermes-android.archived_sessions"
    const val PAGE = 50
    private const val METHOD_NOT_FOUND = -32601
    private const val NOT_FOUND = 4007
    private const val STILL_OPEN = 4023
    const val NEEDS_PLUGIN = "Hermes needs the newer hermes-android plugin to list archived threads."
    const val NEEDS_BRIDGE = "The bridge needs an update to list archived threads."
  }
}

class ThreadArchiveException(message: String) : Exception(message)
