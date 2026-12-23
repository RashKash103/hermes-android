package io.github.rashkash103.hermes.data

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** A thread's newest reply, and when this phone learned of it (epoch ms). */
data class ThreadReply(val text: String, val at: Long)

/**
 * The threads this phone showed last, so opening one again shows it at once while Hermes sends it.
 * Files in the app's own storage, which is never backed up; the newest few are in memory too.
 * Forgotten on unpairing, and one by one as threads are deleted.
 */
class ThreadCache(
  private val dir: File,
  private val now: () -> Long = System::currentTimeMillis,
  private val disk: CoroutineDispatcher = Dispatchers.IO,
) {
  private val recent = object : LinkedHashMap<String, Transcript>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: Map.Entry<String, Transcript>) = size > MAX_IN_MEMORY
  }
  private val files = Mutex()

  /** Newest replies by thread, null for a thread whose file had none; guarded by [recent]. */
  private val replies = HashMap<String, ThreadReply?>()
  private val _replied = MutableSharedFlow<Pair<String, ThreadReply>>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  /** A thread's newest reply, by thread, as a turn seen on this phone ends. */
  val replied: SharedFlow<Pair<String, ThreadReply>> = _replied.asSharedFlow()

  /** The copy in memory, if there is one. */
  fun peek(id: String): Transcript? = synchronized(recent) { recent[id] }

  /** The copy, from memory or its file; null when there is none this version of the app can read. */
  suspend fun get(id: String): Transcript? = peek(id) ?: io {
    val f = file(id)
    if (!f.exists()) return@io null
    try {
      json.decodeFromString(Transcript.serializer(), f.readText()).takeIf { it.sessionId == id }
        ?.also { t -> synchronized(recent) { recent.putIfAbsent(id, t) } }
    } catch (e: Exception) {
      f.delete() // written by another version of the app, or cut short
      null
    }
  }

  /** Keeps [t] in memory only: quick enough for the main thread. */
  fun remember(t: Transcript) {
    if (t.cached || t.items.isEmpty()) return
    // Mid-turn the reply isn't whole: the one before it stands until the turn ends.
    val reply = if (t.running) null else replyOf(t)?.let { ThreadReply(it, now()) }
    val said = synchronized(recent) {
      recent[t.sessionId] = TranscriptReducer.forCache(t).copy(savedAt = now())
      if (reply != null) replies.put(t.sessionId, reply)?.text != reply.text else false
    }
    if (said) _replied.tryEmit(t.sessionId to reply!!)
  }

  /** The newest reply in this phone's copy, for the thread list; null without a copy or a reply. */
  suspend fun reply(id: String): ThreadReply? {
    synchronized(recent) { if (id in replies) return replies[id] }
    return io {
      val f = file(id)
      val copy = if (!f.exists()) null else runCatching { json.decodeFromString(Transcript.serializer(), f.readText()) }.getOrNull()
      val reply = copy?.takeIf { it.sessionId == id }?.let(::replyOf)?.let { ThreadReply(it, f.lastModified()) }
      synchronized(recent) { if (id in replies) replies[id] else reply.also { replies[id] = it } }
    }
  }

  private fun replyOf(t: Transcript): String? =
    t.items.lastOrNull { it is TranscriptItem.Assistant && it.text.isNotBlank() }?.let { (it as TranscriptItem.Assistant).text.trim().take(MAX_REPLY) }

  suspend fun put(t: Transcript) {
    if (t.cached || t.items.isEmpty()) return
    remember(t)
    io {
      // Forgotten meanwhile (deleted, unpaired): don't bring it back.
      val copy = peek(t.sessionId) ?: return@io
      dir.mkdirs()
      val tmp = File(dir, "writing.tmp")
      tmp.writeText(json.encodeToString(Transcript.serializer(), copy))
      tmp.renameTo(file(t.sessionId))
      dir.listFiles { f -> f.extension == "json" }.orEmpty().sortedByDescending { it.lastModified() }.drop(MAX_FILES).forEach { it.delete() }
    }
  }

  suspend fun remove(id: String) {
    synchronized(recent) {
      recent.remove(id)
      replies.remove(id)
    }
    io {
      file(id).delete()
      readList()?.let { p -> if (p.threads.any { it.id == id }) writeList(p.copy(threads = p.threads.filterNot { it.id == id })) }
    }
  }

  /**
   * Keeps the list's first page, so the next launch shows it at once while Hermes is asked again.
   * Nothing is saved as running: a turn running now may be long over by then.
   */
  suspend fun putList(page: ThreadPage) {
    io {
      writeList(
        ThreadPage(
          main = page.main?.copy(running = false),
          threads = page.threads.take(MAX_LISTED).map { it.copy(running = false) },
          nextCursor = null,
          routine = page.routine?.copy(running = false),
        ),
      )
    }
  }

  /** The list's saved first page; null if none, or written by an app it can't read. */
  suspend fun list(): ThreadPage? = io { readList() }

  private fun listFile() = File(dir, "list.page")

  private fun readList(): ThreadPage? {
    val f = listFile()
    if (!f.exists()) return null
    return try {
      json.decodeFromString(ThreadPage.serializer(), f.readText())
    } catch (e: Exception) {
      f.delete()
      null
    }
  }

  private fun writeList(page: ThreadPage) {
    dir.mkdirs()
    val tmp = File(dir, "list.tmp")
    tmp.writeText(json.encodeToString(ThreadPage.serializer(), page))
    tmp.renameTo(listFile())
  }

  suspend fun clear() {
    synchronized(recent) {
      recent.clear()
      replies.clear()
    }
    io { dir.deleteRecursively() }
  }

  // Session ids are Hermes' own, but a file name is made only of safe characters.
  private fun file(id: String) = File(dir, id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(120) + ".json")

  /** One at a time, off the main thread. A full disk only means no copy. */
  private suspend fun <T> io(block: () -> T?): T? = withContext(disk) {
    files.withLock {
      try {
        block()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        null
      }
    }
  }

  private companion object {
    const val MAX_IN_MEMORY = 8
    const val MAX_FILES = 40

    /** Rows of the list kept for the next launch: more than a screen. */
    const val MAX_LISTED = 60

    /** A list row shows one line of it. */
    const val MAX_REPLY = 400
    val json = Json {
      ignoreUnknownKeys = true
      classDiscriminator = "_item"
    }
  }
}
