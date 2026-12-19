package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.objects
import io.github.rashkash103.hermes.core.rpc.string
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A delegated child's transcript, read a page at a time with session.transcript {subagent_id}
 * (tui_gateway/contracts/canonical_stored_reads.py). Rows are display_messages rows, oldest first;
 * the cursor polls for rows written since, and `reset` starts the transcript again.
 */
data class ChildTranscript(
  val rows: List<JsonObject> = emptyList(),
  val cursor: String? = null,
  /** False until the first page, and for a child this session doesn't own. */
  val available: Boolean = false,
  val running: Boolean = true,
  val loaded: Boolean = false,
) {
  /** The next state after one page of the reply [page]. */
  fun merge(page: JsonObject): ChildTranscript {
    val reset = page["reset"]?.jsonPrimitive?.booleanOrNull == true
    val fresh = page.objects("rows")
    return ChildTranscript(
      rows = if (reset) fresh else rows + fresh,
      cursor = page.string("next_cursor") ?: cursor,
      available = page["available"]?.jsonPrimitive?.booleanOrNull ?: available,
      running = page["running"]?.jsonPrimitive?.booleanOrNull ?: false,
      loaded = true,
    )
  }

  /** The rows as the thread would show them. */
  fun transcript(): Transcript =
    TranscriptReducer.fromSnapshot(buildJsonObject { put("display_messages", JsonArray(rows)) })

  /** The text of each user row, to tell when a steer has landed. */
  fun userTexts(): Set<String> =
    rows.filter { it.string("role") == "user" }.mapNotNull { (it["text"] as? JsonPrimitive)?.content?.trim() }.toSet()
}
