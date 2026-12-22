package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.double
import io.github.rashkash103.hermes.core.rpc.objects
import io.github.rashkash103.hermes.core.rpc.string
import kotlinx.serialization.json.JsonObject

/** One of Hermes' kanban boards as the plugin reads it (admin.py kanban), read-only. */
data class KanbanBoard(val boards: List<Pair<String, String>>, val board: String, val columns: List<Column>) {
  data class Column(val key: String, val label: String, val tasks: List<KanbanTask>)

  /** Columns that hold something, in the board's order, with Done last. */
  val filled: List<Column> get() = columns.filter { it.tasks.isNotEmpty() }
  val total: Int get() = columns.sumOf { it.tasks.size }

  companion object {
    fun parse(o: JsonObject): KanbanBoard {
      val tasks = o.objects("tasks").mapNotNull(KanbanTask::parse)
      val declared = o.objects("columns").mapNotNull { c -> c.string("key")?.let { it to (c.string("label") ?: it) } }
      // A status the app doesn't know (a custom workflow) still shows, after the known ones.
      val extra = tasks.map { it.status }.distinct().filter { s -> declared.none { it.first == s } }.map { it to it.replaceFirstChar(Char::uppercase) }
      val ordered = (declared + extra).sortedBy { if (it.first == "done") 1 else 0 }
      return KanbanBoard(
        o.objects("boards").mapNotNull { b -> b.string("slug")?.let { it to (b.string("name")?.ifBlank { null } ?: it) } },
        o.string("board") ?: "default",
        ordered.map { (key, label) -> Column(key, label, tasks.filter { it.status == key }) },
      )
    }
  }
}

data class KanbanTask(
  val id: String,
  val title: String,
  val body: String,
  val status: String,
  val assignee: String,
  val priority: Int,
  val createdAt: Long?,
  val result: String,
  val error: String,
  val blockKind: String,
) {
  /** Why it's blocked, in words, or null. */
  val blockedFor: String?
    get() = if (status != "blocked") null else when (blockKind) {
      "needs_input" -> "Waiting for your answer"
      "dependency" -> "Waiting on another task"
      "capability" -> "Hermes can't do this yet"
      "transient" -> "Will try again"
      else -> "Blocked"
    }

  companion object {
    fun parse(o: JsonObject): KanbanTask? = KanbanTask(
      o.string("id")?.ifBlank { null } ?: return null,
      o.string("title")?.ifBlank { null } ?: return null,
      o.string("body").orEmpty(),
      o.string("status") ?: return null,
      o.string("assignee").orEmpty(),
      o.double("priority")?.toInt() ?: 0,
      o.double("created_at")?.toLong(),
      o.string("result").orEmpty(),
      o.string("error").orEmpty(),
      o.string("block_kind").orEmpty(),
    )
  }
}
