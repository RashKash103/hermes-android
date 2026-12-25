package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.bool
import io.github.rashkash103.hermes.core.rpc.double
import io.github.rashkash103.hermes.core.rpc.obj
import io.github.rashkash103.hermes.core.rpc.objects
import io.github.rashkash103.hermes.core.rpc.string
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** One row of the thread list. */
@kotlinx.serialization.Serializable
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
  /** Pinned in Hermes' sidebar: listed above the others. */
  val pinned: Boolean = false,
  /** Hidden in Hermes: out of Recent and folders, still found by search. */
  val hidden: Boolean = false,
  /** Something happened in it after it was last read (Hermes' last_read_at watermark). */
  val unread: Boolean = false,
) {
  /** A cron or webhook run whose reply was Hermes' "nothing to say" marker: Hermes delivered it nowhere. */
  val silentRun: Boolean get() = source in AUTOMATED_SOURCES && AutonomousSilence.matches(lastReply)

  /** What to call the thread: its title, else its opening message. */
  val label: String get() = title?.takeIf { it.isNotBlank() } ?: preview.lineSequence().firstOrNull()?.takeIf { it.isNotBlank() } ?: "Untitled thread"
}

/** What an open thread is doing (session.active_list's status). */
enum class ThreadActivity {
  Idle,

  /** A turn is running, or about to. */
  Working,

  /** Its turn is paused on a question or an approval. */
  Waiting,
}

/**
 * A page of the thread list. [main] is set on the first page when not searching, and so is
 * [routine]: the newest scheduled run with something to say (or, failing that, the newest run), for
 * the Routines row. Runs of scheduled jobs live under Routines, not in [threads], except in a search.
 */
@kotlinx.serialization.Serializable
data class ThreadPage(
  val main: ThreadSummary?,
  val threads: List<ThreadSummary>,
  val nextCursor: String?,
  val routine: ThreadSummary? = null,
)

/**
 * Lists stored sessions (session.list scope=stored, picker rows) and pins the Main thread on top.
 * Searching uses the gateway's own query, which matches ids and titles; what was said is searched
 * apart ([searchMessages]).
 */
class ThreadListRepository(
  private val gateway: Gateway,
  private val cache: ThreadCache? = null,
  private val now: () -> Long = System::currentTimeMillis,
  /** The threads made temporary on this phone: never listed, even before Hermes' flags say so. */
  val temporaries: TemporaryThreads? = null,
  /** Looks up the Main thread's session id; null when there is none or it can't be found. */
  private val mainSessionId: suspend () -> String?,
) {
  @Volatile private var lastMainId: String? = null

  /**
   * Whether the plugin says which threads are hidden or unread. Without it, the list asks Hermes to
   * leave hidden threads out instead (a cursor belongs to one way of listing, so it stays that way).
   */
  @Volatile private var flagsWork = true

  /** Whether Hermes, through the plugin, says which threads are hidden: hiding is its flag then. */
  val flagsAvailable: Boolean get() = flagsWork

  /**
   * The newest reply each thread was listed with. A thread open somewhere (this phone just opened
   * it) drops out of session.list and comes back only from the tree, which carries no reply: the
   * row would switch from Hermes' reply to the user's opening message. A turn seen on this phone
   * since is newer still, and only its own copy has it ([withReplies]).
   */
  private val replies = java.util.concurrent.ConcurrentHashMap<String, ThreadReply>()

  /** Replies that ended on this phone, by thread, for the rows already on screen. */
  val replied: Flow<Pair<String, ThreadReply>> get() = cache?.replied ?: emptyFlow()

  /** [rows] from the project tree, which carries no replies, each with the newest this phone knows. */
  suspend fun withReplies(rows: List<ThreadSummary>): List<ThreadSummary> = rows.map { t ->
    val newest = listOfNotNull(replies[t.id], cache?.reply(t.id)).maxByOrNull { it.at }
    if (newest == null) t else t.copy(lastReply = newest.text)
  }

  /**
   * What you and Hermes said that matches [query], in any thread (the plugin's search_messages, the
   * store's full-text search), best first; null when this Hermes or bridge can't search messages.
   */
  suspend fun searchMessages(query: String): List<MessageHit>? {
    val q = query.trim().take(MAX_QUERY)
    if (q.isEmpty()) return emptyList()
    return try {
      val out = gateway.call(SEARCH_METHOD, buildJsonObject { put("query", q); put("limit", MAX_HITS) }).jsonObject
      if (out.string("error") != null) return null
      // Not a temporary thread's: nothing of it is found, even while Hermes is deleting it.
      out.objects("hits").mapNotNull(MessageHit::parse).filterNot { it.sessionId in temporaries?.ids?.value.orEmpty() }
    } catch (e: RpcException) {
      if (e.code == METHOD_NOT_FOUND || e.reason == "method_not_allowed") null else throw e
    }
  }

  suspend fun load(query: String? = null, cursor: String? = null): ThreadPage {
    val q = query?.trim()?.take(MAX_QUERY)?.ifEmpty { null }
    // After a restart, the hidden threads the list last had.
    if (seenHidden.isEmpty()) cache?.list()?.threads?.filter { it.hidden }?.let { seen -> seenHidden = seen.associateBy { it.id } }
    var page = loadPage(q, cursor)
    // A page of nothing but silent runs would end the list early: read on to one with something.
    var more = 0
    while (page.threads.isEmpty() && page.main == null && page.nextCursor != null && more++ < MAX_SKIPPED_PAGES) {
      page = loadPage(q, page.nextCursor).copy(routine = page.routine)
    }
    if (q == null && cursor == null) cache?.putList(page)
    return page
  }

  /** The list as Hermes last sent it to this phone, to show while it's asked again; null if none. */
  suspend fun saved(): ThreadPage? = cache?.list()

  /** The threads open in Hermes now (session.active_list), as list rows; empty when it doesn't answer. */
  private suspend fun liveRows(): List<ThreadSummary> = try {
    gateway.call("session.active_list", buildJsonObject {}).jsonObject.objects("sessions").mapNotNull { row ->
      val id = row.string("id") ?: return@mapNotNull null
      if ((row["message_count"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() == 0) return@mapNotNull null
      ThreadSummary(
        id, row.string("title")?.takeIf { it.isNotBlank() }, row.string("preview").orEmpty(), "",
        (row["last_active"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull(),
        running = row.string("status") in setOf("working", "starting", "waiting"),
        source = row.string("source"),
      )
    }
  } catch (e: RpcException) {
    emptyList()
  }

  /**
   * What each open thread is doing, by session id. session.list can't say: its stored scope leaves
   * out open threads, the working ones among them, and the tree they come from has no such field.
   * Empty when Hermes doesn't answer.
   */
  suspend fun activity(): Map<String, ThreadActivity> = try {
    gateway.call("session.active_list", buildJsonObject {}).jsonObject.objects("sessions").mapNotNull { row ->
      val id = row.string("id") ?: return@mapNotNull null
      id to when (row.string("status")) {
        "working", "starting" -> ThreadActivity.Working
        "waiting" -> ThreadActivity.Waiting
        else -> ThreadActivity.Idle
      }
    }.toMap()
  } catch (e: RpcException) {
    emptyMap()
  }

  private suspend fun loadPage(
    q: String?,
    cursor: String?,
    withHidden: Boolean = flagsWork,
    /** The project tree, when a first try already read it. */
    tree: List<ThreadSummary>? = null,
  ): ThreadPage {
    // From before Hermes answers: a turn that ends meanwhile is the newer one.
    val asked = now()
    val result = try {
      gateway.call(
        "session.list",
        buildJsonObject {
          put("scope", "stored")
          put("picker", true)
          put("limit", PAGE)
          // Hidden threads too: the list keeps them in their own section.
          if (withHidden) put("include_hidden", true)
          q?.let { put("query", it) }
          cursor?.let { put("cursor", it) }
        },
      ).jsonObject
    } catch (e: RpcException) {
      // A bridge from before hidden threads were listed refuses the parameter.
      if (!withHidden || e.reason != "invalid_params" || cursor != null) throw e
      flagsWork = false
      return loadPage(q, null, withHidden = false)
    }
    val next = result.string("next_cursor")
    val listed = parse(result)
    listed.forEach { if (it.lastReply.isNotBlank()) replies[it.id] = ThreadReply(it.lastReply, asked) }
    if (replies.size > MAX_REPLIES) replies.clear()
    val treeRows = if (q != null || cursor != null) null else tree ?: withReplies(treeRows())
    val merged = if (treeRows == null) listed else merge(listed, treeRows)
    // A hidden thread Hermes is working on is in neither: the stored listing leaves out open threads,
    // and the tree leaves out hidden ones. The live list has it; it joins if Hermes says it's hidden.
    val known = merged.mapTo(HashSet()) { it.id }
    val live = if (withHidden && treeRows != null) liveRows().filterNot { it.id in known } else emptyList()
    // A hidden thread seen before that none of those has now (open in Hermes and not in the live
    // list: Hermes' own Bot Chat, say) stays, while the plugin says it's still there and hidden.
    val carried = if (withHidden && treeRows != null) {
      val have = known + live.map { it.id }
      seenHidden.values.filterNot { it.id in have }
    } else {
      emptyList()
    }
    val all = if (!withHidden) {
      merged
    } else {
      // A lookup that fails once (a slow plugin, a dropped call) keeps the last answer: without it
      // the Hidden section would empty for one refresh and its threads show in Recent.
      val flags = flags(merged.map { it.id } + live.map { it.id } + carried.map { it.id })?.also { lastFlags = lastFlags + it }
        ?: lastFlags.takeIf { it.isNotEmpty() && !flagsMissing }
      if (flags == null && cursor == null) {
        // Nothing says which are hidden: list again without them (for good, with no plugin to ask).
        if (flagsMissing) flagsWork = false
        return loadPage(q, null, withHidden = false, tree = treeRows)
      }
      // Open hidden threads have no reply in the live list: this phone's copy stands in, until the
      // plugin says Hermes' own (below).
      val stillHidden = { t: ThreadSummary -> flags.orEmpty()[t.id]?.first == true && t.id !in archivedIds }
      withFlags(merged + withReplies((live + carried).filter(stillHidden)), flags.orEmpty(), lastReplies)
    }.filterNot { it.id in temporaryIds || it.id in temporaries?.ids?.value.orEmpty() }
    if (q == null && cursor == null && withHidden) seenHidden = all.filter { it.hidden }.associateBy { it.id }
    if (q != null) return ThreadPage(null, all.filterNot { it.silentRun }, next)
    val rows = all.filterNot { it.source == ROUTINE_SOURCE || it.silentRun }
    if (cursor != null) return ThreadPage(null, rows, next)
    val runs = all.filter { it.source == ROUTINE_SOURCE }
    val routine = runs.firstOrNull { !it.silentRun } ?: runs.firstOrNull()
    // A lookup that fails once (a slow bridge, a dropped call) keeps the last answer: without it
    // Main would drop into the list for one refresh and jump back on the next.
    val mainId = (runCatching { mainSessionId() }.getOrNull()?.also { lastMainId = it } ?: lastMainId)
      ?: return ThreadPage(null, rows, next, routine)
    val main = rows.firstOrNull { it.id == mainId }
      ?: ThreadSummary(mainId, null, "", "", null, running = false, source = "matrix")
    return ThreadPage(main, rows.filterNot { it.id == mainId }, next, routine)
  }

  /**
   * Which of [ids] are hidden or unread, by id, from the hermes-android plugin (thread_flags): Hermes'
   * listing says neither. Null when the plugin can't answer.
   */
  suspend fun flags(ids: List<String>): Map<String, Pair<Boolean, Boolean>>? {
    if (ids.isEmpty()) return emptyMap()
    return try {
      val out = gateway.call(
        FLAGS_METHOD,
        buildJsonObject { put("session_ids", kotlinx.serialization.json.JsonArray(ids.distinct().take(MAX_FLAGS).map { kotlinx.serialization.json.JsonPrimitive(it) })) },
      ).jsonObject
      flagsMissing = false
      if (out.string("error") != null) return null
      val flags = out.obj("flags")
      // A temporary thread (docs/temporary.md) is listed nowhere, searches included.
      flags?.forEach { (id, f) -> if ((f as? JsonObject)?.bool("temporary") == true) temporaryIds = temporaryIds + id }
      flags?.forEach { (id, f) -> archivedIds = if ((f as? JsonObject)?.bool("archived") == true) archivedIds + id else archivedIds - id }
      // Hermes' newest reply in each, shaped as its list shapes one: the list has none for a thread
      // open somewhere, so without it a row's line would change with where the row came from.
      flags?.forEach { (id, f) -> (f as? JsonObject)?.string("reply")?.takeIf { it.isNotBlank() }?.let { lastReplies = lastReplies + (id to it) } }
      if (lastReplies.size > MAX_REPLIES) lastReplies = emptyMap()
      flags?.mapNotNull { (id, f) ->
        val o = f as? JsonObject ?: return@mapNotNull null
        id to ((o.bool("hidden") == true) to (o.bool("unread") == true))
      }?.toMap()
    } catch (e: RpcException) {
      // Hermes without the plugin, or a bridge from before it allowed the call.
      flagsMissing = e.code == METHOD_NOT_FOUND || e.reason == "method_not_allowed"
      null
    }
  }

  /** The threads [flags] said are temporary: never listed. */
  @Volatile private var temporaryIds: Set<String> = emptySet()

  /** The hidden threads the last full list had, kept while Hermes' listings leave one out. */
  @Volatile private var seenHidden: Map<String, ThreadSummary> = emptyMap()

  /** The threads [flags] said are archived: out of the lists. */
  @Volatile private var archivedIds: Set<String> = emptySet()

  /** Hermes' newest reply in each thread, as [flags] last said it. */
  @Volatile private var lastReplies: Map<String, String> = emptyMap()

  /** What [flags] last said of each thread, for when a lookup fails. */
  @Volatile private var lastFlags: Map<String, Pair<Boolean, Boolean>> = emptyMap()

  /** The last [flags] call failed because Hermes has no such method: no plugin. */
  @Volatile private var flagsMissing = false

  /**
   * The newest threads of every node in Hermes' project tree (folders, Home and directory groups),
   * one call. session.list scope=stored leaves out threads still open somewhere (Desktop's live
   * feed) and ones a crash left unended (gateway/session_listing.py stored_picker_sessions); the
   * tree, which Hermes' own sidebar reads, has them all.
   */
  private suspend fun treeRows(): List<ThreadSummary> = try {
    gateway.call("projects.tree", buildJsonObject { put("preview_limit", PAGE) })
      .jsonObject.objects("projects").flatMap(FolderRepository::nodeRows)
  } catch (e: RpcException) {
    emptyList()
  }

  companion object {
    const val PAGE = 50
    const val FLAGS_METHOD = "plugin.hermes-android.thread_flags"
    const val SEARCH_METHOD = "plugin.hermes-android.search_messages"
    private const val MAX_HITS = 30
    private const val MAX_FLAGS = 200
    private const val METHOD_NOT_FOUND = -32601

    /** [rows] with what [flags] says of each: (hidden, unread) by id. */
    internal fun withFlags(rows: List<ThreadSummary>, flags: Map<String, Pair<Boolean, Boolean>>, replies: Map<String, String> = emptyMap()) = rows.map { t ->
      val flagged = flags[t.id]?.let { (hidden, unread) -> t.copy(hidden = hidden, unread = unread) } ?: t
      // Hermes' own words over this phone's copy, which may be older.
      replies[t.id]?.let { flagged.copy(lastReply = it) } ?: flagged
    }
    private const val MAX_QUERY = 200
    private const val MAX_SKIPPED_PAGES = 4
    private const val MAX_REPLIES = 2000

    /** [listed] rows (they carry the last reply and whether it's running) plus the tree's others, newest first. */
    internal fun merge(listed: List<ThreadSummary>, tree: List<ThreadSummary>): List<ThreadSummary> {
      val known = listed.mapTo(HashSet()) { it.id }
      // The tree's rows carry no reply, so an automated run there can't be told silent or not; one
      // that ended is in the list itself, with its reply.
      val extra = tree.filterNot { it.id in known || it.source in AUTOMATED_SOURCES }.distinctBy { it.id }
      // Hermes already orders its list; re-sort only to place what the tree adds.
      val all = if (extra.isEmpty()) listed else (listed + extra).sortedByDescending { it.lastActive ?: 0.0 }
      // Pinned threads first, as in Hermes' sidebar; each part keeps its order.
      return all.sortedByDescending { it.pinned }
    }

    fun parse(result: JsonObject): List<ThreadSummary> = result.objects("sessions").mapNotNull { row ->
      val id = row.string("session_id") ?: row.string("id") ?: return@mapNotNull null
      // A thread opened and left before anything was sent: Hermes lists it as closed and unviewed
      // until something opens it again, and it would show as "Untitled thread".
      if (row.string("title").isNullOrBlank() && row.string("preview").isNullOrBlank() &&
        row.string("last_reply").isNullOrBlank() && (row.double("message_count") ?: 0.0) == 0.0
      ) {
        return@mapNotNull null
      }
      ThreadSummary(
        id = id,
        title = row.string("title"),
        preview = row.string("preview").orEmpty(),
        lastReply = row.string("last_reply").orEmpty(),
        lastActive = row.double("last_active_at") ?: row.double("started_at"),
        running = row.bool("running") == true,
        source = row.string("source"),
        pinned = row.bool("pinned") == true,
      )
    }
  }
}

/** A run of a scheduled job (cron/scheduler.py runs it with platform "cron"). */
internal const val ROUTINE_SOURCE = "cron"

/** Hermes sessions started by its scheduler or a webhook route, not by a person. */
internal val AUTOMATED_SOURCES = setOf(ROUTINE_SOURCE, "webhook")

/**
 * One message that matched a search: its thread, who said it, and an excerpt with each match
 * between >>> and <<< (Hermes' snippet markers).
 */
data class MessageHit(val rowId: Long?, val sessionId: String, val title: String, val fromYou: Boolean, val snippet: String, val at: Double?) {
  /** The excerpt as plain text and the ranges of its matches. */
  val parts: Pair<String, List<IntRange>> get() = marks(snippet)

  companion object {
    fun parse(o: JsonObject): MessageHit? = MessageHit(
      o.double("row_id")?.toLong(),
      o.string("session_id")?.takeIf { it.isNotBlank() } ?: return null,
      o.string("title").orEmpty(),
      o.string("role") == "user",
      o.string("snippet")?.takeIf { it.isNotBlank() } ?: return null,
      o.double("timestamp")?.takeIf { it > 0 },
    )

    /** "a >>>b<<< c" → ("a b c", [2..2]). A stray marker is dropped. */
    internal fun marks(snippet: String): Pair<String, List<IntRange>> {
      val text = StringBuilder()
      val ranges = mutableListOf<IntRange>()
      var i = 0
      var open = -1
      while (i < snippet.length) {
        when {
          snippet.startsWith(">>>", i) -> { open = text.length; i += 3 }
          snippet.startsWith("<<<", i) -> {
            if (open in 0 until text.length) ranges += open until text.length
            open = -1
            i += 3
          }
          else -> { text.append(snippet[i]); i++ }
        }
      }
      return text.toString().replace('\n', ' ') to ranges
    }
  }
}
