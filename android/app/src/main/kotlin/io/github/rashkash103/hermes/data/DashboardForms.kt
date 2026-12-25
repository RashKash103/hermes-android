package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.objects
import io.github.rashkash103.hermes.core.rpc.string
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Where a form's message stands, for its status panel. */
sealed interface FormStatus {
  data object Sending : FormStatus

  /** Hermes has it and is working; [needsYou] once it opened a prompt (an approval, a question). */
  data class Working(val needsYou: Boolean = false) : FormStatus

  /** The turn ended; [reply] is Hermes' last words, when they could be read. */
  data class Done(val reply: String?) : FormStatus

  data class Failed(val why: String) : FormStatus
}

/**
 * The thread each kept dashboard's forms last sent to, on this phone, for a dashboard Hermes never
 * said a thread of (shown before the plugin noted them): its forms keep to one thread.
 */
interface FormThreads {
  fun get(artifactId: String): String?

  fun put(artifactId: String, sessionId: String)
}

/**
 * Sends a dashboard form's message to its thread, as the user's own message through the bridge
 * (which checks it like any other: no slash commands, no bare "yes" to an open approval), then
 * follows the turn by the hermes-android plugin's broadcasts, which carry IDs only.
 */
class DashboardForms(
  private val gateway: Gateway,
  /** Where submissions run, so one outlives its form scrolling away or its dashboard closing. */
  private val scope: CoroutineScope? = null,
  private val threads: FormThreads? = null,
  private val foreground: ForegroundReporter? = null,
  private val send: suspend (sessionId: String, text: String, submissionId: String) -> Unit,
) {
  private val statuses = MutableStateFlow<Map<String, FormStatus>>(emptyMap())
  private val jobs = HashMap<String, Job>()
  private val texts = HashMap<String, Pair<String?, String>>()
  private val artifacts = HashMap<String, String?>()

  /** Where the form [key] (a thread's dashboard's form) stands: null when nothing was sent from it. */
  fun status(key: String): Flow<FormStatus?> = statuses.map { it[key] }.distinctUntilChanged()

  /**
   * Sends [text] for the form [key], and follows it, whatever happens to the form: to [sessionId],
   * else to the thread the kept dashboard [artifactId]'s forms sent to before, else to a new one.
   */
  @Synchronized
  fun start(key: String, sessionId: String?, text: String, artifactId: String? = null) {
    texts[key] = sessionId to text
    artifacts[key] = artifactId
    run(key, submit(sessionId, text, artifactId))
  }

  /** Sends the form [key]'s last message again. */
  @Synchronized
  fun retry(key: String) {
    val (sessionId, text) = texts[key] ?: return
    run(key, submit(sessionId, text, artifacts[key]))
  }

  /** Bumped when a dashboard's forms start a thread of their own, for [threadOf]'s readers. */
  private val started = MutableStateFlow(0)

  /** The thread [artifactId]'s forms sent to before, on this phone, as it changes. */
  fun threadOf(artifactId: String): Flow<String?> = started.map { threads?.get(artifactId) }.distinctUntilChanged()

  /** [sessionId] counts as on screen, so it sends this phone no push, until the returned call. */
  fun onScreen(sessionId: String): () -> Unit = foreground?.cover(sessionId) ?: {}

  /** The thread a form sends to: [sessionId], or the one [artifactId]'s forms sent to before. */
  fun threadFor(sessionId: String?, artifactId: String?): String? = sessionId ?: artifactId?.let { threads?.get(it) }

  /** [threadFor], or a new thread for the dashboard, which its forms then keep to. */
  private suspend fun threadOrNew(sessionId: String?, artifactId: String?): String {
    threadFor(sessionId, artifactId)?.let { id ->
      artifactId?.let { threads?.put(it, id) }
      return id
    }
    return startThread(artifactId)
  }

  /** A new thread, which [artifactId]'s forms then keep to. */
  private suspend fun startThread(artifactId: String?): String {
    val created = gateway.call("session.create", createParams()) as? JsonObject
    val id = created?.string("session_id")?.takeIf { it.isNotBlank() } ?: throw java.io.IOException("Hermes didn't start a thread.")
    artifactId?.let { threads?.put(it, id) }
    started.update { it + 1 }
    return id
  }

  /**
   * With nothing sent from the form [key] on record (the app started again, or the ask came from the
   * thread), shows Hermes working in [sessionId] while it is, and its reply when it's done.
   */
  @Synchronized
  fun followIfWorking(key: String, given: String?, artifactId: String? = null) {
    if (key in statuses.value || jobs[key]?.isActive == true) return
    val sessionId = threadFor(given, artifactId) ?: return
    run(
      key,
      channelFlow {
        // Listening first, so a turn that ends while the check below runs isn't missed.
        val ended = CompletableDeferred<Unit>()
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
          gateway.events.first { it.type == TURN_ENDED && (it.payload.string("session_id") ?: it.sessionId) == sessionId }
          ended.complete(Unit)
        }
        if (!working(sessionId)) {
          watcher.cancel()
          return@channelFlow
        }
        send(FormStatus.Working())
        val finished = withTimeoutOrNull(MAX_WAIT_MILLIS) { ended.await() } != null
        watcher.cancel()
        send(FormStatus.Done(if (finished) lastReply(sessionId) else null))
      },
    )
  }

  @Synchronized
  fun dismiss(key: String) {
    jobs.remove(key)?.cancel()
    texts.remove(key)
    statuses.update { it - key }
  }

  private fun run(key: String, flow: Flow<FormStatus>) {
    val scope = scope ?: return
    jobs.remove(key)?.cancel()
    jobs[key] = scope.launch { flow.collect { s -> statuses.update { it + (key to s) } } }
  }

  /** Whether a turn is running in [sessionId] now (session.active_list). */
  private suspend fun working(sessionId: String): Boolean = try {
    (gateway.call("session.active_list", buildJsonObject {}) as? JsonObject)?.objects("sessions")
      ?.any { it.string("id") == sessionId && it.string("status") in setOf("working", "starting", "waiting") } == true
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
    false
  }

  fun submit(given: String?, text: String, artifactId: String? = null): Flow<FormStatus> = channelFlow {
    send(FormStatus.Sending)
    val sessionId = try {
      threadOrNew(given, artifactId)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      send(FormStatus.Failed(e.message ?: "Couldn't start a thread for it."))
      return@channelFlow
    }
    val ended = CompletableDeferred<Unit>()
    var needsYou = false
    // The watcher and the sender both report Working; the lock keeps "needs you" from being undone.
    val lock = Mutex()
    // Listening starts before the message goes, so a quick turn's end isn't missed.
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
      gateway.events
        .filter { (it.type == TURN_ENDED || it.type == PROMPT_OPENED) && (it.payload.string("session_id") ?: it.sessionId) == sessionId }
        .collect { e ->
          if (e.type == PROMPT_OPENED) {
            lock.withLock {
              needsYou = true
              send(FormStatus.Working(needsYou = true))
            }
          } else {
            ended.complete(Unit)
          }
        }
    }
    try {
      this@DashboardForms.send(sessionId, text, "form_" + UUID.randomUUID().toString().replace("-", ""))
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      watcher.cancel()
      // Its thread was deleted: a kept dashboard's forms go on in a new one.
      if (artifactId != null && e is io.github.rashkash103.hermes.core.bridge.BridgeException && e.status == 404) {
        val fresh = try {
          startThread(artifactId)
        } catch (e2: CancellationException) {
          throw e2
        } catch (e2: Exception) {
          send(FormStatus.Failed(e2.message ?: "Couldn't start a thread for it."))
          return@channelFlow
        }
        submit(fresh, text, null).collect { send(it) }
        return@channelFlow
      }
      send(FormStatus.Failed(e.message ?: "Couldn't send it."))
      return@channelFlow
    }
    lock.withLock { if (!needsYou) send(FormStatus.Working()) }
    val finished = withTimeoutOrNull(MAX_WAIT_MILLIS) { ended.await() } != null
    watcher.cancel()
    send(FormStatus.Done(if (finished) lastReply(sessionId) else null))
  }

  /** Hermes' newest reply in the thread, read without attaching to it. */
  private suspend fun lastReply(sessionId: String): String? = try {
    val page = gateway.call(
      "session.transcript",
      buildJsonObject {
        put("session_id", sessionId)
        put("order", "latest")
        put("limit", 8)
      },
    ) as? JsonObject
    page?.objects("rows")?.lastOrNull { it.string("role") == "assistant" && !it.string("text").isNullOrBlank() }?.string("text")
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
    null
  }

  private companion object {
    const val TURN_ENDED = "plugin.hermes-android.turn.ended"
    const val PROMPT_OPENED = "plugin.hermes-android.prompt.opened"
    const val MAX_WAIT_MILLIS = 15 * 60_000L
  }
}
