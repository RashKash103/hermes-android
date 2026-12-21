package io.github.rashkash103.hermes.data

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * The threads this phone showed last, so opening one again shows it at once while Hermes sends it.
 * Files in the app's own storage, which is never backed up; the newest few are in memory too.
 * Forgotten on unpairing, and one by one as threads are deleted.
 */
class ThreadCache(private val dir: File) {
  private val recent = object : LinkedHashMap<String, Transcript>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: Map.Entry<String, Transcript>) = size > MAX_IN_MEMORY
  }
  private val files = Mutex()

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
    synchronized(recent) { recent[t.sessionId] = TranscriptReducer.forCache(t) }
  }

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
    synchronized(recent) { recent.remove(id) }
    io { file(id).delete() }
  }

  suspend fun clear() {
    synchronized(recent) { recent.clear() }
    io { dir.deleteRecursively() }
  }

  // Session ids are Hermes' own, but a file name is made only of safe characters.
  private fun file(id: String) = File(dir, id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(120) + ".json")

  /** One at a time, off the main thread. A full disk only means no copy. */
  private suspend fun <T> io(block: () -> T?): T? = withContext(Dispatchers.IO) {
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
    val json = Json {
      ignoreUnknownKeys = true
      classDiscriminator = "_item"
    }
  }
}
