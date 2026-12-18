package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.bool
import io.github.rashkash103.hermes.core.rpc.double
import io.github.rashkash103.hermes.core.rpc.objects
import io.github.rashkash103.hermes.core.rpc.string
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** One row of the thread list. */
data class ThreadSummary(
  val id: String,
  val title: String?,
  /** The first thing the user asked. */
  val preview: String,
  /** The newest message, when the gateway sends it. */
  val lastReply: String,
  /** Unix seconds. */
  val lastActive: Double?,
  val running: Boolean,
  val source: String?,
) {
  /** What to call the thread: its title, else its opening message. */
  val label: String get() = title?.takeIf { it.isNotBlank() } ?: preview.lineSequence().firstOrNull()?.takeIf { it.isNotBlank() } ?: "Untitled thread"
}

/** A page of the thread list. [main] is set on the first page when not searching. */
data class ThreadPage(
  val main: ThreadSummary?,
  val threads: List<ThreadSummary>,
  val nextCursor: String?,
)

/**
 * Lists stored sessions (session.list scope=stored, picker rows) and pins the Main thread on top.
 * Searching uses the gateway's own query, which matches titles and message text.
 */
class ThreadListRepository(
  private val gateway: Gateway,
  /** Looks up the Main thread's session id; null when there is none or it can't be found. */
  private val mainSessionId: suspend () -> String?,
) {
  suspend fun load(query: String? = null, cursor: String? = null): ThreadPage {
    val q = query?.trim()?.take(MAX_QUERY)?.ifEmpty { null }
    val result = gateway.call(
      "session.list",
      buildJsonObject {
        put("scope", "stored")
        put("picker", true)
        put("limit", PAGE)
        q?.let { put("query", it) }
        cursor?.let { put("cursor", it) }
      },
    ).jsonObject
    val rows = parse(result)
    val next = result.string("next_cursor")
    if (q != null || cursor != null) return ThreadPage(null, rows, next)
    val mainId = runCatching { mainSessionId() }.getOrNull()
      ?: return ThreadPage(null, rows, next)
    val main = rows.firstOrNull { it.id == mainId }
      ?: ThreadSummary(mainId, null, "", "", null, running = false, source = "matrix")
    return ThreadPage(main, rows.filterNot { it.id == mainId }, next)
  }

  companion object {
    const val PAGE = 50
    private const val MAX_QUERY = 200

    fun parse(result: JsonObject): List<ThreadSummary> = result.objects("sessions").mapNotNull { row ->
      val id = row.string("session_id") ?: row.string("id") ?: return@mapNotNull null
      ThreadSummary(
        id = id,
        title = row.string("title"),
        preview = row.string("preview").orEmpty(),
        lastReply = row.string("last_reply").orEmpty(),
        lastActive = row.double("last_active_at") ?: row.double("started_at"),
        running = row.bool("running") == true,
        source = row.string("source"),
      )
    }
  }
}
