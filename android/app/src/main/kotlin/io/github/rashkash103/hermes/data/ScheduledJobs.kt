package io.github.rashkash103.hermes.data

import java.time.Instant
import java.time.OffsetDateTime
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** A scheduled job, as cron.manage lists it (cron/job_args.py _format_job). */
data class ScheduledJob(
  val id: String,
  val name: String,
  /** How Hermes says when it runs: "every day at 08:00". */
  val schedule: String,
  /**
   * Its instruction: whole when the plugin's cron_jobs answered, else the start Hermes' list sends
   * (at most 100 characters, then "...").
   */
  val prompt: String,
  val skills: List<String>,
  val paused: Boolean,
  /** "completed" or "error" for a job that's done; else "scheduled" or "paused". */
  val state: String,
  val nextRun: Instant?,
  val lastRun: Instant?,
  /** "ok", "error" and so on, or null before the first run. */
  val lastStatus: String?,
  val lastError: String?,
  /** It runs once: scheduled "once at…"/"once in…", or set to repeat once. */
  val once: Boolean = false,
) {
  val failed: Boolean get() = lastStatus == "error" || state == "error"

  companion object {
    fun of(o: JsonObject): ScheduledJob? {
      fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
      val id = str("job_id") ?: str("id") ?: return null
      val enabled = (o["enabled"] as? JsonPrimitive)?.booleanOrNull ?: true
      val state = str("state") ?: if (enabled) "scheduled" else "paused"
      return ScheduledJob(
        id = id,
        name = str("name") ?: id,
        schedule = str("schedule")?.takeIf { it != "?" }.orEmpty(),
        prompt = str("prompt_preview").orEmpty(),
        skills = (o["skills"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
        paused = !enabled || state == "paused",
        state = state,
        nextRun = time(str("next_run_at")),
        lastRun = time(str("last_run_at")),
        lastStatus = str("last_status"),
        lastError = str("last_error") ?: str("last_fire_error") ?: str("last_delivery_error"),
        once = str("schedule").orEmpty().startsWith("once") || str("repeat") in setOf("once", "1/1"),
      )
    }

    /** Hermes writes times as ISO 8601 with an offset; a bare one is taken as UTC. */
    fun time(s: String?): Instant? = s?.let {
      runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() ?: runCatching { Instant.parse(it) }.getOrNull()
        ?: runCatching { java.time.LocalDateTime.parse(it).toInstant(java.time.ZoneOffset.UTC) }.getOrNull()
    }
  }
}

/**
 * The profile's scheduled jobs, through cron.manage: list, pause, resume, remove. Making one stays
 * with Hermes itself (the bridge refuses "add"): a job runs unattended under cron's approval mode.
 */
@Singleton
class ScheduledJobs @Inject constructor(private val gateway: Gateway) {
  /**
   * Every job, paused ones included, soonest first and paused ones last, each with its whole
   * instruction when the plugin can give it (else the 100 characters cron.manage sends).
   */
  suspend fun list(): Result<List<ScheduledJob>> = call("list") { r ->
    (r["jobs"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(ScheduledJob::of) }
      .sortedWith(compareBy<ScheduledJob>({ it.paused }, { it.nextRun ?: Instant.MAX }, { it.name.lowercase() }))
  }.map { jobs -> withDetails(jobs, details()) }

  /** plugin.hermes-android.cron_jobs: each job's whole instruction and whether it runs once; empty without the plugin. */
  private suspend fun details(): JsonObject = try {
    ((gateway.call(DETAILS, JsonObject(emptyMap())) as? JsonObject)?.get("jobs") as? JsonObject) ?: JsonObject(emptyMap())
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
    JsonObject(emptyMap())
  }

  suspend fun pause(id: String): Result<Unit> = call("pause", id) {}

  suspend fun resume(id: String): Result<Unit> = call("resume", id) {}

  suspend fun remove(id: String): Result<Unit> = call("remove", id) {}

  private suspend fun <T> call(action: String, id: String? = null, read: (JsonObject) -> T): Result<T> = try {
    val r = gateway.call(
      "cron.manage",
      buildJsonObject {
        put("action", action)
        if (id != null) put("name", id) else put("include_disabled", true)
      },
    ) as? JsonObject ?: JsonObject(emptyMap())
    // cronjob() reports its own failures as {"success": false, "error": ...}.
    if ((r["success"] as? JsonPrimitive)?.booleanOrNull == false) {
      Result.failure(IllegalStateException((r["error"] as? JsonPrimitive)?.contentOrNull ?: "Hermes couldn't do that"))
    } else {
      Result.success(read(r))
    }
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Result.failure(e)
  }
}

/** [jobs] with what plugin.hermes-android.cron_jobs says of each: its whole instruction, and whether it runs once. */
internal fun withDetails(jobs: List<ScheduledJob>, details: JsonObject): List<ScheduledJob> = jobs.map { job ->
  val d = details[job.id] as? JsonObject ?: return@map job
  job.copy(
    prompt = (d["prompt"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: job.prompt,
    once = (d["once"] as? JsonPrimitive)?.booleanOrNull ?: job.once,
  )
}

internal const val DETAILS = "plugin.hermes-android.cron_jobs"
