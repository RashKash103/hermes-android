package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.bool
import io.github.rashkash103.hermes.core.rpc.double
import io.github.rashkash103.hermes.core.rpc.long
import io.github.rashkash103.hermes.core.rpc.obj
import io.github.rashkash103.hermes.core.rpc.objects
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.core.rpc.strings
import java.util.UUID
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * A folder is a Hermes project (projects.db): a name, an optional colour and the threads filed in
 * it. The phone never attaches disk folders to one (docs/spikes/models-projects-commands.md §2).
 */
data class Folder(
  val id: String,
  val name: String,
  /** "#RRGGBB", or null for the theme's colour. */
  val color: String?,
  val count: Int,
)

/** The folder colours the app offers: Material hues that read on light and dark. */
val FOLDER_COLORS = listOf("#4F6BED", "#1E9E75", "#C2185B", "#E65100", "#7B1FA2", "#00838F", "#8D6E63")

/**
 * Hermes projects as folders: listing comes from projects.tree (explicit projects only: no
 * git-root auto groups, no Home), the threads in one from projects.project_sessions, and filing
 * a thread is session.mutate sidebar project_membership.
 */
class FolderRepository(private val gateway: Gateway) {
  suspend fun list(): List<Folder> {
    val tree = gateway.call("projects.tree", buildJsonObject { put("preview_limit", 0) }).jsonObject
    return parseTree(tree)
  }

  /** The threads in folder [id], newest first. */
  suspend fun threads(id: String): List<ThreadSummary> {
    val r = gateway.call(
      "projects.project_sessions",
      buildJsonObject {
        put("project_id", id)
        put("limit", PAGE)
      },
    ).jsonObject
    return parseProjectSessions(r)
  }

  suspend fun create(name: String, color: String?): Folder {
    val r = gateway.call(
      "projects.create",
      buildJsonObject {
        put("name", name.trim().take(MAX_NAME))
        color?.let { put("color", it) }
      },
    ).jsonObject
    val p = r.obj("project") ?: throw IllegalStateException("Hermes didn't make the folder")
    return Folder(p.string("id").orEmpty(), p.string("name") ?: name, p.string("color"), 0)
  }

  suspend fun update(id: String, name: String, color: String?) {
    gateway.call(
      "projects.update",
      buildJsonObject {
        put("id", id)
        put("name", name.trim().take(MAX_NAME))
        put("color", color.orEmpty()) // "" clears
      },
    )
  }

  /** Deletes the folder; its threads stay and go back to no folder. */
  suspend fun delete(id: String) {
    gateway.call("projects.delete", buildJsonObject { put("id", id) })
  }

  /**
   * Files thread [sessionId] in folder [folderId], or takes it out of any with null ("detached":
   * Hermes then won't file it by its working folder either). The mutation needs the session's
   * revision, which only a subscription reports: resume without messages, mutate, detach.
   */
  suspend fun move(sessionId: String, folderId: String?) {
    val snap = gateway.call(
      "session.resume",
      buildJsonObject {
        put("session_id", sessionId)
        put("omit_messages", true)
      },
    ).jsonObject
    try {
      var revision = snap.long("revision") ?: 0
      var generation = snap.long("execution_generation") ?: 0
      // One id for both tries: a refusal stores no receipt (persistence/authority/runtime.py:626).
      val requestId = "app-" + UUID.randomUUID()
      repeat(2) { attempt ->
        try {
          gateway.call("session.mutate", sidebarParams(sessionId, revision, generation, folderId, requestId))
          return
        } catch (e: RpcException) {
          if (attempt > 0 || e.reason != "revision_conflict") throw e
          revision = e.data?.long("revision") ?: (revision + 1)
          generation = e.data?.long("execution_generation") ?: generation
        }
      }
    } finally {
      snap.string("subscription_id")?.let { sub ->
        runCatching {
          gateway.call(
            "session.detach",
            buildJsonObject {
              put("session_id", sessionId)
              put("subscription_id", sub)
            },
          )
        }
      }
    }
  }

  companion object {
    const val PAGE = 100
    const val MAX_NAME = 80

    internal fun parseTree(tree: JsonObject): List<Folder> = tree.objects("projects")
      .filter { it.bool("isAuto") != true && it.bool("isNoProject") != true }
      .mapNotNull { n ->
        val id = n.string("id") ?: return@mapNotNull null
        Folder(id, n.string("label") ?: "Folder", n.string("color")?.takeIf { HEX.matches(it) }, n.long("sessionCount")?.toInt() ?: n.strings("sessionIds").size)
      }

    /** Every session row in a hydrated project node: its repos' lanes, then the shelf; newest first. */
    internal fun parseProjectSessions(r: JsonObject): List<ThreadSummary> {
      val node = r.obj("project") ?: return emptyList()
      val rows = node.objects("repos").flatMap { repo -> repo.objects("groups").flatMap { it.objects("sessions") } } +
        node.objects("shelfSessions") + node.objects("previewSessions")
      return rows.mapNotNull { row ->
        val id = row.string("id") ?: return@mapNotNull null
        ThreadSummary(
          id = id,
          title = row.string("title"),
          preview = row.string("preview").orEmpty(),
          lastReply = "",
          lastActive = row.double("last_active") ?: row.double("started_at"),
          running = false,
          source = row.string("source"),
        )
      }.distinctBy { it.id }.sortedByDescending { it.lastActive ?: 0.0 }
    }

    internal fun sidebarParams(
      sessionId: String,
      revision: Long,
      generation: Long,
      folderId: String?,
      requestId: String = "app-" + UUID.randomUUID(),
    ) = buildJsonObject {
      put("session_id", sessionId)
      put("request_id", requestId)
      put("expected_revision", revision)
      put("expected_generation", generation)
      put("operation", "sidebar")
      put(
        "payload",
        buildJsonObject {
          put(
            "project_membership",
            buildJsonObject {
              if (folderId == null) {
                put("state", "detached")
              } else {
                put("state", "assigned")
                put("project_id", folderId)
              }
            },
          )
        },
      )
    }

    private val HEX = Regex("#[0-9A-Fa-f]{6}")
  }
}
