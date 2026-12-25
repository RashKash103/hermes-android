package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** subagent.list correcting the cards: shapes from tui_gateway/methods_subagents.py. */
class SubagentRosterTest {
  private fun obj(json: String): JsonObject = GatewayJson.parseToJsonElement(json).jsonObject

  private var seq = 0L

  private fun ev(type: String, payload: String) = GatewayEvent(type, "s1", obj(payload), ++seq, "e", 1)

  private fun Transcript.apply(vararg events: GatewayEvent) = events.fold(this) { t, e -> TranscriptReducer.apply(t, e, now = 0) }

  /** Two children of delegation d1; the turn that started them has ended. */
  private val delegated = Transcript(sessionId = "s1").apply(
    ev("message.start", """{"turn_id":"t1"}"""),
    ev("subagent.spawn_requested", """{"subagent_id":"a","delegation_id":"d1","goal":"Read docs","task_index":0,"task_count":2}"""),
    ev("subagent.spawn_requested", """{"subagent_id":"b","delegation_id":"d1","goal":"Run tests","task_index":1,"task_count":2}"""),
    ev("subagent.start", """{"subagent_id":"a","goal":"Read docs"}"""),
    ev("subagent.start", """{"subagent_id":"b","goal":"Run tests"}"""),
    ev("message.complete", """{"text":"Started two subagents in the background."}"""),
  )

  private fun agents(t: Transcript) = t.items.filterIsInstance<TranscriptItem.Subagents>().flatMap { it.agents }.associateBy { it.id }

  @Test
  fun stillLiveAfterItsTurnIsBackgroundAndOneNotListedEnded() {
    val t = TranscriptReducer.subagentRoster(
      delegated,
      obj("""{"subagents":[{"subagent_id":"a","goal":"Read docs","status":"running","last_tool":"read_file","model":"m1"}],"delegations":[]}"""),
    )
    val a = agents(t)
    assertEquals("running", a.getValue("a").status)
    assertTrue(a.getValue("a").background)
    assertEquals("m1", a.getValue("a").model)
    assertEquals(listOf("read_file"), a.getValue("a").tools)
    assertEquals("ended", a.getValue("b").status)
    assertTrue(a.getValue("b").finished)
  }

  @Test
  fun aFailedBackgroundTaskSaysWhy() {
    val t = TranscriptReducer.subagentRoster(
      delegated,
      obj("""{"subagents":[],"delegations":[{"delegation_id":"d1","task_index":1,"goal":"Run tests","status":"timeout","error":"Stalled for 10 minutes"}]}"""),
    )
    val b = agents(t).getValue("b")
    assertEquals("timeout", b.status)
    assertTrue(b.failed)
    assertEquals("Stalled for 10 minutes", b.summary)
  }

  @Test
  fun eachTasksOutcomeSettlesItsCardAfterTheRosterForgotIt() {
    // Hermes 1.1 keeps every finished task's status: "completed" is no longer a guessed "ended".
    val t = TranscriptReducer.subagentRoster(
      delegated,
      obj("""{"subagents":[],"delegations":[{"delegation_id":"d1","task_index":1,"goal":"Run tests","status":"failed","error":"3 tests failed"}],
        "outcomes":[{"delegation_id":"d1","task_index":0,"status":"completed"},{"delegation_id":"d1","task_index":1,"status":"failed"}]}"""),
    )
    val a = agents(t)
    assertEquals("completed", a.getValue("a").status)
    assertFalse(a.getValue("a").failed)
    assertEquals("failed", a.getValue("b").status)
    assertEquals("3 tests failed", a.getValue("b").summary)
  }

  @Test
  fun whileATurnRunsAnUnlistedChildIsLeftBe() {
    val running = Transcript(sessionId = "s1").apply(
      ev("message.start", """{"turn_id":"t1"}"""),
      ev("subagent.spawn_requested", """{"subagent_id":"a","delegation_id":"d1","goal":"Read docs"}"""),
    )
    val t = TranscriptReducer.subagentRoster(running, obj("""{"subagents":[],"delegations":[]}"""))
    assertEquals("queued", agents(t).getValue("a").status)
  }

  @Test
  fun aChildRunningInAThreadJustOpenedGetsACard() {
    val t = TranscriptReducer.subagentRoster(
      Transcript(sessionId = "s1"),
      obj("""{"subagents":[{"subagent_id":"z","goal":"Watch the deploy","status":"running","child_session_id":"c1"}],"delegations":[]}"""),
    )
    val z = agents(t).getValue("z")
    assertEquals("Watch the deploy", z.goal)
    assertTrue(z.openable)
    assertEquals("c1", z.childSessionId)
  }

  @Test
  fun itsCompletionClearsTheBackgroundMark() {
    val bg = TranscriptReducer.subagentRoster(delegated, obj("""{"subagents":[{"subagent_id":"a","status":"running"}]}"""))
    val done = bg.apply(ev("subagent.complete", """{"subagent_id":"a","status":"completed","summary":"Read them all."}"""))
    val a = agents(done).getValue("a")
    assertEquals("completed", a.status)
    assertFalse(a.background)
  }
}
