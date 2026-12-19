package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.ui.jobs.moment
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledJobsTest {
  // As cron/job_args.py _format_job lists them.
  private val list = """
    {"success": true, "count": 3, "jobs": [
      {"job_id": "p1", "name": "Weekly review", "schedule": "Sun at 18:00", "prompt_preview": "Review the week",
       "next_run_at": null, "last_run_at": null, "last_status": null, "enabled": false, "state": "paused", "skills": []},
      {"job_id": "r1", "name": "Release check", "schedule": "Mon, Thu at 10:00", "prompt_preview": "Research dates",
       "next_run_at": "2026-12-21T10:00:00-05:00", "last_run_at": "2026-12-17T10:00:00-05:00", "last_status": "error",
       "last_error": "web_search: rate limited", "enabled": true, "state": "scheduled", "skills": ["release-tracker"]},
      {"job_id": "m1", "name": "Morning brief", "schedule": "every day at 08:00", "prompt_preview": "Summarize my day",
       "next_run_at": "2026-12-20T08:00:00-05:00", "last_run_at": "2026-12-19T08:00:01-05:00", "last_status": "ok",
       "enabled": true, "state": "scheduled", "skills": []}
    ]}
  """.trimIndent()

  private fun gateway(reply: String = list) = ThreadRepositoryTest.FakeGateway().apply {
    handlers["cron.manage"] = { p -> GatewayJson.parseToJsonElement(if ((p["action"] as JsonPrimitive).content == "list") list else reply) }
  }

  @Test
  fun listsSoonestFirstAndPausedLastWithPausedIncluded() = runBlocking {
    val g = gateway()
    val jobs = ScheduledJobs(g).list().getOrThrow()
    assertEquals(listOf("Morning brief", "Release check", "Weekly review"), jobs.map { it.name })
    assertEquals("true", g.calls.single().second["include_disabled"].toString())
    val check = jobs[1]
    assertTrue(check.failed)
    assertEquals("web_search: rate limited", check.lastError)
    assertEquals(listOf("release-tracker"), check.skills)
    assertEquals(Instant.parse("2026-12-21T15:00:00Z"), check.nextRun)
    assertTrue(jobs[2].paused)
  }

  @Test
  fun actionsNameTheJobByItsId() = runBlocking {
    val g = gateway("""{"success": true, "job": {}}""")
    ScheduledJobs(g).pause("m1").getOrThrow()
    ScheduledJobs(g).resume("m1").getOrThrow()
    ScheduledJobs(g).remove("m1").getOrThrow()
    assertEquals(
      listOf("pause", "resume", "remove"),
      g.calls.map { (it.second["action"] as JsonPrimitive).content },
    )
    assertTrue(g.calls.all { (it.second["name"] as JsonPrimitive).content == "m1" })
  }

  @Test
  fun hermesOwnFailureIsAFailure() = runBlocking {
    val r = ScheduledJobs(gateway("""{"success": false, "error": "Job 'x' not found"}""")).pause("x")
    assertEquals("Job 'x' not found", r.exceptionOrNull()?.message)
  }

  @Test
  fun momentsReadNaturally() {
    val zone = ZoneId.of("America/New_York")
    val now = Instant.parse("2026-12-19T17:00:00Z") // Sat noon
    val locale = java.util.Locale.getDefault()
    java.util.Locale.setDefault(java.util.Locale.US)
    try {
      assertEquals("tomorrow 8:00 AM", moment(Instant.parse("2026-12-20T13:00:00Z"), now, zone).replace('\u202F', ' '))
    assertEquals("Mon 10:00 AM", moment(Instant.parse("2026-12-21T15:00:00Z"), now, zone).replace('\u202F', ' '))
    assertEquals("yesterday 8:00 AM", moment(Instant.parse("2026-12-18T13:00:00Z"), now, zone).replace('\u202F', ' '))
    assertEquals("Jan 5, 10:00 AM", moment(Instant.parse("2027-01-05T15:00:00Z"), now, zone).replace('\u202F', ' '))
    } finally {
      java.util.Locale.setDefault(locale)
    }
  }
}
