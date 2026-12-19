package io.github.rashkash103.hermes.widget

import io.github.rashkash103.hermes.core.bridge.RecentThread
import io.github.rashkash103.hermes.core.bridge.ThreadSummary
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import java.io.File
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

/** One thread as the widget shows it. */
@Serializable
data class WidgetThread(val sessionId: String, val title: String, val preview: String = "", val running: Boolean = false)

/**
 * What the home-screen widget shows, saved so it draws without the network: what needs the user,
 * the Main thread's last reply and the newest other threads. [paired] false asks to pair.
 */
@Serializable
data class WidgetSnapshot(
  val paired: Boolean = false,
  /** Open prompts plus memory writes waiting for review. */
  val needsYou: Int = 0,
  val main: WidgetThread? = null,
  val recent: List<WidgetThread> = emptyList(),
  /** Epoch millis of the last refresh that reached the bridge; 0 for never. */
  val updatedAt: Long = 0,
  /** The last refresh failed, so what's shown may be old. */
  val stale: Boolean = false,
) {
  companion object {
    const val RECENT = 5
    private const val UNTITLED = "New thread"

    fun of(prompts: Int, memory: Int, main: ThreadSummary?, recent: List<RecentThread>, now: Long) = WidgetSnapshot(
      paired = true,
      needsYou = prompts + memory,
      main = main?.let { WidgetThread(it.sessionId, "Main", it.preview.orEmpty().oneLine()) },
      recent = recent
        .filter { it.sessionId != main?.sessionId }
        .take(RECENT)
        .map { WidgetThread(it.sessionId, it.title?.trim()?.ifEmpty { null } ?: UNTITLED, it.preview.orEmpty().oneLine(), it.running) },
      updatedAt = now,
    )

    private fun String.oneLine() = split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ").take(200)
  }
}

/** The saved snapshot, as one JSON file in the app's own storage. */
/**
 * Bumped whenever a widget's snapshot is written. A Glance session outlives one update, and its
 * content reads the snapshot again on each bump: reading it once in provideGlance would draw the
 * old one when update() recomposes a session that's still running.
 */
object WidgetChanges {
  val count = kotlinx.coroutines.flow.MutableStateFlow(0L)

  fun bump() = count.update { it + 1 }
}

class WidgetStore(private val file: File) {
  fun read(): WidgetSnapshot = try {
    if (file.exists()) GatewayJson.decodeFromString(file.readText()) else WidgetSnapshot()
  } catch (e: Exception) {
    WidgetSnapshot()
  }

  fun write(snapshot: WidgetSnapshot) {
    val tmp = File(file.parentFile, file.name + ".tmp")
    tmp.writeText(GatewayJson.encodeToString(WidgetSnapshot.serializer(), snapshot))
    if (!tmp.renameTo(file)) {
      file.writeText(tmp.readText())
      tmp.delete()
    }
    WidgetChanges.bump()
  }

  companion object {
    fun of(context: android.content.Context) = WidgetStore(File(context.filesDir, "widget.json"))
  }
}
