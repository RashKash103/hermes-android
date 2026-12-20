package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.bridge.StateWrite
import io.github.rashkash103.hermes.core.bridge.UserState
import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressTest {
  private fun tracker(json: String) = Tracker.parse(GatewayJson.parseToJsonElement(json).jsonObject)

  private val ref = "0123456789abcdef"

  private fun record(status: String = "running", steps: String = STEPS, percent: String = "null", updated: Double = 2.0) =
    """{"id":"ship","ref":"$ref","session_id":"s1","title":"Ship it","status":"$status","steps":$steps,"percent":$percent,
    "note":"Which branch?","hidden":false,"version":3,"started_at":1.0,"updated_at":$updated}"""

  @Test
  fun stepsGiveTheFractionAndWhereItIs() {
    val t = tracker(record())!!
    assertEquals(Tracker.Status.Running, t.status)
    // Two done, one under way (half), one to go, one skipped (not counted): 2.5 of 4.
    assertEquals(2.5f / 4, t.fraction, 0.001f)
    assertEquals("Step 3 of 4", t.position)
    assertEquals("Run the tests", t.current?.label)
  }

  @Test
  fun aPercentageWinsOverSteps() {
    val t = tracker(record(percent = "40"))!!
    assertEquals(0.4f, t.fraction, 0.001f)
    val bare = tracker(record(steps = "[]", percent = "140"))!!
    assertEquals(1f, bare.fraction, 0.001f)
    assertEquals("100%", bare.position)
  }

  @Test
  fun doneIsWholeAndUnknownStatusesAreDropped() {
    assertEquals(1f, tracker(record(status = "done"))!!.fraction, 0.001f)
    assertTrue(tracker(record(status = "done"))!!.status.concluded)
    assertNull(tracker(record(status = "exploded")))
    assertNull(tracker(record().replace(ref, "Ship it")))
  }

  @Test
  fun aConcludingCallIsASummaryNotAStep() {
    fun tool(args: String, output: String?) = TranscriptItem.Tool(
      "k", "show_progress", "", GatewayJson.parseToJsonElement(args).jsonObject, ToolStatus.Succeeded, output, null,
    )
    val live = tool("""{"progress_id":"ship-the-fix","status":"done"}""", """{"progress_id":"ship-the-fix","title":"Ship the fix","status":"done","steps_done":4,"steps_total":4}""")
    val c = ProgressConclusion.of(live)!!
    assertEquals("Ship the fix", c.title)
    assertEquals(4, c.total)
    // From the stored transcript: arguments only, so the id in words.
    val stored = ProgressConclusion.of(tool("""{"progress_id":"ship-the-fix","status":"cancelled"}""", null))!!
    assertEquals("Ship the fix", stored.title)
    assertEquals(Tracker.Status.Cancelled, stored.status)
    assertNull(ProgressConclusion.of(tool("""{"progress_id":"x","current":2}""", null)))
    assertNull(ProgressConclusion.of(tool("""{"progress_id":"x","status":"done"}""", """{"error":"nope"}""")))
  }

  private class Bridge(var revision: Long = 0, var state: JsonObject = JsonObject(emptyMap())) : StateRemote {
    override suspend fun get() = UserState(revision, state)

    override suspend fun put(revision: Long, state: JsonObject): StateWrite {
      if (revision != this.revision) return StateWrite.Conflict(UserState(this.revision, this.state))
      this.revision++
      this.state = state
      return StateWrite.Saved(this.revision)
    }
  }

  @Test
  fun pinsAreRefsInTheSharedStateAndTellTheLockScreen() = runBlocking {
    val gw = ThreadRepositoryTest.FakeGateway()
    gw.handlers[ProgressRepository.METHOD] = { GatewayJson.parseToJsonElement("""{"trackers":[${record()}]}""") }
    val bridge = Bridge(state = GatewayJson.parseToJsonElement("""{"pins":[{"thread":"s1","ref":"aaaa"}]}""").jsonObject)
    val shown = mutableListOf<Pair<String, Tracker?>>()
    val repo = ProgressRepository(gw, { bridge }, onPinned = { r, t -> shown += r to t })
    assertNull(repo.setPinned(ref, "s1", true, now = 5))
    // Artifact pins are left alone; the tracker's pin holds its ref and thread, never its title.
    assertTrue(bridge.state.containsKey("pins"))
    val stored = bridge.state[ProgressRepository.KEY] as JsonArray
    assertEquals("""[{"ref":"$ref","thread":"s1","at":5}]""", stored.toString())
    assertEquals(ref, shown.single().first)
    assertEquals("Ship it", shown.single().second?.title)
    assertTrue(repo.isPinned(ref))

    assertNull(repo.setPinned(ref, "s1", false))
    assertEquals("[]", bridge.state[ProgressRepository.KEY].toString())
    assertNull(shown.last().second)
  }

  @Test
  fun aThreadsTrackersFollowTheirChanges() = runTest {
    val gw = ThreadRepositoryTest.FakeGateway()
    var current = record()
    gw.handlers[ProgressRepository.METHOD] = { GatewayJson.parseToJsonElement("""{"trackers":[$current]}""") }
    val repo = ProgressRepository(gw, { null })
    val seen = mutableListOf<List<Tracker>>()
    val job = launch { repo.watchThread("s1").collect { seen += it } }
    testScheduler.advanceUntilIdle()
    assertEquals(Tracker.Status.Running, seen.last().single().status)
    current = record(status = "waiting", updated = 3.0)
    val payload = GatewayJson.parseToJsonElement("""{"ref":"$ref","session_id":"s1","status":"waiting"}""").jsonObject
    gw.events.emit(GatewayEvent(ProgressRepository.EVENT, null, payload, null, null, null))
    testScheduler.advanceUntilIdle()
    assertEquals(Tracker.Status.Waiting, seen.last().single().status)
    // Another thread's tracker isn't this one's.
    val other = GatewayJson.parseToJsonElement("""{"ref":"fedcba9876543210","session_id":"s2","status":"running"}""").jsonObject
    gw.events.emit(GatewayEvent(ProgressRepository.EVENT, null, other, null, null, null))
    testScheduler.advanceUntilIdle()
    assertEquals(1, seen.last().size)
    job.cancel()
  }

  companion object {
    const val STEPS = """[{"label":"Read","state":"done"},{"label":"Change","state":"done"},{"label":"Run the tests","state":"active"},
      {"label":"Lint","state":"skipped"},{"label":"Open the PR","state":"pending"}]"""
  }
}
