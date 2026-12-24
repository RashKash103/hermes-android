package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.bool
import io.github.rashkash103.hermes.core.rpc.double
import io.github.rashkash103.hermes.core.rpc.objects
import io.github.rashkash103.hermes.core.rpc.string
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One run of a routine: its session, when it started, and what it said in the end. */
data class RoutineRun(
  val sessionId: String,
  val startedAt: Instant?,
  /** The run's last reply; null when it has none or it couldn't be read. */
  val reply: String?,
) {
  /** Hermes' "nothing to say" marker: the run was delivered nowhere. */
  val silent: Boolean get() = reply != null && AutonomousSilence.matches(reply)
}

data class RoutineRunsPage(val runs: List<RoutineRun>, val more: Boolean)

/**
 * A routine's (scheduled job's) runs, newest first, a page at a time: the hermes-android plugin
 * names them (plugin.hermes-android.cron_runs, from Hermes' own store), and each run's last reply
 * comes from its transcript. Hermes keeps every run as its own session; this puts them in one line.
 */
class RoutineRuns @Inject constructor(private val gateway: Gateway) {
  suspend fun page(jobId: String, offset: Int = 0): RoutineRunsPage = coroutineScope {
    val r = try {
      gateway.call(
        METHOD,
        buildJsonObject {
          put("job_id", jobId)
          put("limit", PAGE)
          if (offset > 0) put("offset", offset)
        },
      ) as? JsonObject ?: JsonObject(emptyMap())
    } catch (e: RpcException) {
      when {
        e.code == METHOD_NOT_FOUND || e.reason == "unknown_method" -> throw RoutineRunsUnavailable(NEEDS_PLUGIN)
        e.reason == "method_not_allowed" -> throw RoutineRunsUnavailable(NEEDS_BRIDGE)
        else -> throw e
      }
    }
    r.string("error")?.let { throw RoutineRunsUnavailable(it) }
    val reads = Semaphore(PARALLEL_READS)
    val runs = r.objects("runs").map { ref -> async { reads.withPermit { read(ref) } } }.awaitAll().filterNotNull()
    RoutineRunsPage(runs, r.bool("more") == true)
  }

  /**
   * The routine (scheduled job) whose run [sessionId] is, or null: not a run, or Hermes can't say
   * (no plugin's cron_run_of, an older bridge, offline). Only reads.
   */
  suspend fun jobOf(sessionId: String): String? = try {
    val r = gateway.call(RUN_OF, buildJsonObject { put("session_id", sessionId) }) as? JsonObject
    r?.string("job_id")
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
    null
  }

  private suspend fun read(ref: JsonObject): RoutineRun? {
    val id = ref.string("session_id") ?: return null
    val started = ref.double("started_at")?.let { Instant.ofEpochMilli((it * 1000).toLong()) }
    return RoutineRun(id, started, lastReply(id))
  }

  private suspend fun lastReply(id: String): String? = try {
    val page = gateway.call(
      "session.transcript",
      buildJsonObject {
        put("session_id", id)
        put("order", "latest")
        put("limit", REPLY_ROWS)
      },
    ) as? JsonObject
    // The newest rows, oldest first within the page.
    val rows = page?.objects("rows").orEmpty()
    TranscriptReducer.fromSnapshot(buildJsonObject { put("display_messages", JsonArray(rows)) })
      .items.filterIsInstance<TranscriptItem.Assistant>().lastOrNull { it.text.isNotBlank() }?.text
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
    null
  }

  companion object {
    const val METHOD = "plugin.hermes-android.cron_runs"
    const val RUN_OF = "plugin.hermes-android.cron_run_of"
    const val PAGE = 10
    private const val REPLY_ROWS = 20
    private const val PARALLEL_READS = 4
    private const val METHOD_NOT_FOUND = -32601
    const val NEEDS_PLUGIN = "Hermes needs the newer hermes-android plugin to show a routine's runs."
    const val NEEDS_BRIDGE = "The bridge needs an update to show a routine's runs."
  }
}

class RoutineRunsUnavailable(message: String) : Exception(message)
