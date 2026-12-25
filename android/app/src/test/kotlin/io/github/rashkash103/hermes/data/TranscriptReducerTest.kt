package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.data.TranscriptItem.Assistant
import io.github.rashkash103.hermes.data.TranscriptItem.Tool
import io.github.rashkash103.hermes.data.TranscriptItem.User
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptReducerTest {
  private fun obj(json: String): JsonObject = GatewayJson.parseToJsonElement(json).jsonObject

  private var seq = 10L

  private fun ev(type: String, payload: String = "{}", seq: Long? = ++this.seq, session: String = "s1", gen: Long? = 7) =
    GatewayEvent(type, session, obj(payload), seq, "e1", gen)

  private val base = TranscriptReducer.fromSnapshot(
    obj(
      """{"session_id":"s1","messages":[{"role":"user","content":"hi","row_id":1},
      {"role":"assistant","content":"hello","row_id":2},{"role":"tool","content":"x","row_id":3}],
      "running":false,"execution_generation":6,"revision":2,"last_sequence":10,"replay_epoch":"e1",
      "info":{"title":"Garden"},"prompts":[]}""",
    ),
  )

  private fun Transcript.apply(vararg events: GatewayEvent) = events.fold(this) { t, e -> TranscriptReducer.apply(t, e) }

  @Test
  fun aSentMessageOutlivesASnapshotTakenBeforeHermesStoredIt() {
    val sent = TranscriptReducer.localSubmit(base, "c1", "plan the beds").apply(ev("message.start", """{"turn_id":"t2"}"""))
    // Mid-turn, the stored history still ends at "hello": the message stays, after the stored rows.
    val midTurn = TranscriptReducer.keepUnsaved(sent, base)
    assertEquals(listOf("hi", "hello", "plan the beds"), midTurn.items.filter { it is User || it is Assistant }.map { (it as? User)?.text ?: (it as Assistant).text })
    // Once Hermes stored the turn, the stored row stands in for it.
    val stored = TranscriptReducer.fromSnapshot(
      obj(
        """{"session_id":"s1","messages":[{"role":"user","content":"hi","row_id":1},{"role":"assistant","content":"hello","row_id":2},
        {"role":"user","content":"plan the beds","row_id":4},{"role":"assistant","content":"Here's a plan.","row_id":5}],"running":false,"prompts":[]}""",
      ),
    )
    val after = TranscriptReducer.keepUnsaved(midTurn, stored)
    assertEquals(1, after.items.count { it is User && it.text == "plan the beds" })
    assertTrue(after.items.none { it.key.startsWith("local-") })
    // Another thread's snapshot takes nothing from this one.
    assertEquals(base.copy(sessionId = "s2"), TranscriptReducer.keepUnsaved(sent, base.copy(sessionId = "s2")))
  }

  @Test
  fun snapshotBuildsHistory() {
    assertEquals("Garden", base.title)
    assertEquals(listOf(User("row-1", "hi", rowId = 1), Assistant("row-2", "hello", streaming = false, rowId = 2)), base.items)
    assertEquals(10, base.lastSequence)
    assertEquals(6, base.executionGeneration)
    assertFalse(base.running)
  }

  @Test
  fun displayProjectionRebuildsToolsAndThinking() {
    // Shape from tui_gateway/session_history.py: tool rows without output (except edit tools),
    // reasoning on the assistant row, raw messages ignored once display rows are present.
    val t = TranscriptReducer.fromSnapshot(
      obj(
        """{"session_id":"s1","messages":[{"role":"user","content":"raw","row_id":1}],
        "display_messages":[
        {"role":"user","text":"list files","row_id":1,"timestamp":1.0},
        {"role":"assistant","text":"","reasoning":"Checking the tree.","row_id":2},
        {"role":"tool","name":"terminal","context":"ls -la","tool_call_id":"call_1","args":{"command":"ls -la"}},
        {"role":"tool","name":"patch","context":"app.kt","tool_call_id":"call_2","content":"applied"},
        {"role":"assistant","text":"Two files.","row_id":4}]}""",
      ),
    )
    assertEquals(
      listOf(
        User("row-1", "list files", rowId = 1),
        TranscriptItem.Thinking("row-2-think", "Checking the tree.", streaming = false),
        Tool("tool-call_1", "terminal", "ls -la", obj("""{"command":"ls -la"}"""), ToolStatus.Succeeded, null, null),
        Tool("tool-call_2", "patch", "app.kt", null, ToolStatus.Succeeded, "applied", null),
        Assistant("row-4", "Two files.", streaming = false, rowId = 4),
      ),
      t.items,
    )
  }

  @Test
  fun snapshotWithOpenPromptsAndCronDelivery() {
    val t = TranscriptReducer.fromSnapshot(
      obj(
        """{"session_id":"s1","running":true,"messages":[
        {"role":"user","content":"[Cron delivery: Morning brief]\nRain at 3pm.","row_id":4}],
        "prompts":[{"kind":"approval","prompt_id":"p1","execution_generation":3,"command":"rm -rf build",
        "description":"recursive delete","choices":["once","deny","always"]}]}""",
      ),
    )
    val delivery = t.items[0] as TranscriptItem.ScheduledDelivery
    assertEquals("Morning brief", delivery.jobName)
    assertEquals("Rain at 3pm.", delivery.text)
    val approval = t.openPrompt as TranscriptItem.Approval
    assertEquals("rm -rf build", approval.command)
    assertEquals(listOf("once", "deny", "always"), approval.choices)
    assertEquals(3, approval.generation)
  }

  @Test
  fun streamingTurn() {
    var t = TranscriptReducer.localSubmit(base, "c1", "list files")
    assertTrue((t.items.last() as User).pending)
    assertTrue(t.awaitingReply)
    t = t.apply(
      ev("message.start", """{"turn_id":"t1"}"""),
      ev("message.delta", """{"text":"Here","turn_id":"t1","segment":0,"offset":0}"""),
      ev("message.delta", """{"text":" you go","turn_id":"t1","segment":0,"offset":4}"""),
    )
    assertFalse((t.items[2] as User).pending)
    assertEquals(Assistant("a-t1-0", "Here you go", streaming = true), t.items.last())
    assertTrue(t.running)
    assertEquals(7, t.executionGeneration)
    assertFalse(t.awaitingReply)
    t = t.apply(ev("message.complete", """{"text":"Here you go.","status":"complete","outcome":"completed"}"""))
    assertEquals(Assistant("a-t1-0", "Here you go.", streaming = false), t.items.last())
    assertFalse(t.running)
  }

  @Test
  fun replayedEventsAreIgnored() {
    val delta = ev("message.delta", """{"text":"a","turn_id":"t1"}""")
    val t = base.apply(delta, delta)
    assertEquals("a", (t.items.last() as Assistant).text)
    val old = ev("message.delta", """{"text":"b","turn_id":"t1"}""", seq = 5)
    assertEquals(t, TranscriptReducer.apply(t, old))
  }

  @Test
  fun newEpochResetsDedupe() {
    val t = base.apply(GatewayEvent("message.delta", "s1", obj("""{"text":"x","turn_id":"t9"}"""), 3, "e2", 1))
    assertEquals("x", (t.items.last() as Assistant).text)
    assertEquals("e2", t.replayEpoch)
  }

  @Test
  fun eventsForOtherSessionsAreIgnored() {
    assertEquals(base, base.apply(ev("message.delta", """{"text":"x","turn_id":"t"}""", session = "s2")))
  }

  @Test
  fun toolLifecycle() {
    var t = base.apply(
      ev("message.start", """{"turn_id":"t1"}"""),
      ev("tool.generating", """{"name":"terminal"}"""),
    )
    assertEquals(ToolStatus.Generating, (t.items.last() as Tool).status)
    t = t.apply(
      ev(
        "tool.start",
        """{"tool_id":"c1","name":"terminal","context":"ls -la","tool_call_id":"c1","tool_name":"terminal","args":{"command":"ls -la"}}""",
      ),
    )
    val running = t.items.last() as Tool
    assertEquals("tool-c1", running.key)
    assertEquals(ToolStatus.Running, running.status)
    assertEquals("ls -la", running.summary)
    assertEquals(1, t.items.count { it is Tool })
    assertTrue(t.awaitingReply.not())
    t = t.apply(ev("tool.complete", """{"tool_call_id":"c1","tool_name":"terminal","is_error":false,"result":"total 0","duration_s":0.04}"""))
    val done = t.items.last() as Tool
    assertEquals(ToolStatus.Succeeded, done.status)
    assertEquals("total 0", done.output)
    assertEquals(0.04, done.durationSeconds!!, 1e-9)
    assertTrue(t.awaitingReply)
  }

  @Test
  fun failedTool() {
    val t = base.apply(
      ev("tool.start", """{"tool_call_id":"c2","tool_name":"terminal","context":"rm"}"""),
      ev("tool.complete", """{"tool_call_id":"c2","is_error":true,"result":"BLOCKED: denied by user"}"""),
    )
    assertEquals(ToolStatus.Failed, (t.items.last() as Tool).status)
  }

  @Test
  fun textAfterToolStartsNewBubbleAndStaysInIt() {
    val t = base.apply(
      ev("message.delta", """{"text":"Checking.","turn_id":"t1"}"""),
      ev("tool.start", """{"tool_call_id":"c1","tool_name":"terminal"}"""),
      ev("tool.complete", """{"tool_call_id":"c1","is_error":false,"result":"ok"}"""),
      ev("message.delta", """{"text":"Done","turn_id":"t1"}"""),
      ev("message.delta", """{"text":" now.","turn_id":"t1"}"""),
    )
    val bubbles = t.items.filterIsInstance<Assistant>().drop(1)
    assertEquals(listOf("Checking.", "Done now."), bubbles.map { it.text })
    assertEquals(listOf(false, true), bubbles.map { it.streaming })
    // A final text that does not extend the last segment does not overwrite it.
    val done = t.apply(ev("message.complete", """{"text":"Checking. Done now.","status":"complete"}"""))
    assertEquals(listOf("Checking.", "Done now."), done.items.filterIsInstance<Assistant>().drop(1).map { it.text })
  }

  @Test
  fun completeWithoutDeltasAddsReply() {
    val t = base.apply(ev("message.complete", """{"text":"Whole reply","status":"complete"}"""))
    assertEquals("Whole reply", (t.items.last() as Assistant).text)
  }

  @Test
  fun interruptedAndFailedTurns() {
    var t = base.apply(
      ev("message.delta", """{"text":"Partial","turn_id":"t1"}"""),
      ev("message.complete", """{"text":"Partial","status":"interrupted","outcome":"cancelled"}"""),
    )
    assertTrue((t.items.last() as Assistant).interrupted)
    t = base.apply(
      ev("tool.start", """{"tool_call_id":"c1","tool_name":"terminal"}"""),
      ev("message.complete", """{"text":"","status":"error","failure_reason":"model unavailable"}"""),
    )
    assertEquals(ToolStatus.Failed, (t.items.first { it is Tool } as Tool).status)
    assertEquals("model unavailable", (t.items.last() as TranscriptItem.TurnFailure).message)
  }

  @Test
  fun approvalRequestAndSettle() {
    var t = base.apply(
      ev("approval.request", """{"kind":"approval","prompt_id":"p1","execution_generation":7,"command":"rm -rf build","description":"d","choices":["once","deny"]}"""),
    )
    assertEquals("p1", (t.openPrompt as TranscriptItem.Approval).promptId)
    // A replayed request does not duplicate the card.
    t = TranscriptReducer.apply(t, GatewayEvent("approval.request", "s1",
      obj("""{"kind":"approval","prompt_id":"p1","execution_generation":7,"command":"rm -rf build"}"""), null, null, 7))
    assertEquals(1, t.items.count { it is TranscriptItem.Approval })
    t = t.apply(ev("approval.settled", """{"prompt_id":"p1","execution_generation":7}"""))
    assertNull(t.openPrompt)
  }

  @Test
  fun aJobCardCarriesItsJobsWhyAndEffect() {
    val t = base.apply(
      ev("approval.request", """{"kind":"approval","prompt_id":"p2","execution_generation":7,"command":"cron_create","description":"Two jobs",
        "choices":["once","deny","session","always"],"approval_kind":"schedule","why":"Hermes asks before a job.",
        "jobs":[{"index":1,"name":"Morning weather","summary":"Every day at 7:00"},{"index":2,"name":"Release check","summary":"Mondays"}],
        "effect":{"action":"send","recipients":["bob@example.com"],"account":"work","reversible":false,"unreadable":[]},"runs_on":"device"}"""),
    )
    val a = t.openPrompt as TranscriptItem.Approval
    assertTrue(a.schedule)
    assertEquals(listOf(1, 2), a.jobs.map { it.index })
    assertEquals("Release check", a.jobs[1].name)
    assertEquals("Hermes asks before a job.", a.why)
    assertEquals(TranscriptItem.ApprovalEffect("send", listOf("bob@example.com"), "work", false), a.effect)
    assertEquals("device", a.runsOn)
    // A command card stays a command card.
    val c = base.apply(ev("approval.request", """{"kind":"approval","prompt_id":"p3","execution_generation":7,"command":"ls","approval_kind":"command"}""")).openPrompt as TranscriptItem.Approval
    assertFalse(c.schedule)
    assertNull(c.approvalKind)
  }

  @Test
  fun aTurnStartsOnlyTheMessageThatStartedItAndShowsOneSentElsewhere() {
    var t = TranscriptReducer.localSubmit(base, "a1", "write the report")
    t = TranscriptReducer.localSubmit(t, "a2", "then email it", waiting = true)
    t = t.apply(ev("message.start", """{"turn_id":"t1","user_submission_id":"a1","user_text":"write the report"}"""))
    val users = { x: Transcript -> x.items.filterIsInstance<TranscriptItem.User>().associateBy { it.key } }
    assertFalse(users(t).getValue("local-a1").pending)
    // Still waiting behind the turn.
    assertTrue(users(t).getValue("local-a2").waiting)
    assertEquals(1, t.items.count { it is TranscriptItem.User && it.text == "write the report" })
    t = t.apply(ev("message.complete", """{"text":"Done","status":"complete"}"""))
    t = t.apply(ev("message.start", """{"turn_id":"t2","user_submission_id":"a2","user_text":"then email it"}"""))
    assertFalse(users(t).getValue("local-a2").waiting)
    assertFalse(users(t).getValue("local-a2").pending)
    t = t.apply(ev("message.complete", """{"text":"Sent","status":"complete"}"""))
    // From the desktop: shown live, once, even when its start is sent again.
    t = t.apply(ev("message.start", """{"turn_id":"t3","user_submission_id":"desk-9","user_text":"and archive it"}"""))
    t = t.apply(ev("message.start", """{"turn_id":"t3","user_submission_id":"desk-9","user_text":"and archive it"}"""))
    assertEquals(1, t.items.count { it is TranscriptItem.User && it.text == "and archive it" })
    // An automation turn's card isn't a person's message.
    t = t.apply(ev("message.complete", """{"text":"ok","status":"complete"}"""))
    t = t.apply(ev("message.start", """{"turn_id":"t4","display_kind":"async_result","display_text":"Build finished","user_text":"x"}"""))
    assertEquals(0, t.items.count { it is TranscriptItem.User && it.text == "x" })
  }

  @Test
  fun clarifyRequest() {
    val t = base.apply(
      ev("clarify.request", """{"kind":"clarify","prompt_id":"q1","execution_generation":7,"question":"Which branch?","choices":["main","dev"],"multi_select":false}"""),
    )
    val q = t.openPrompt as TranscriptItem.Question
    assertEquals("Which branch?", q.question)
    assertEquals(listOf("main", "dev"), q.choices)
  }

  @Test
  fun reasoningStreamsThenCollapses() {
    var t = TranscriptReducer.apply(base, ev("reasoning.delta", """{"text":"Thinking"}"""), now = 1_000)
    t = TranscriptReducer.apply(t, ev("reasoning.delta", """{"text":" hard"}"""), now = 4_000)
    assertEquals(TranscriptItem.Thinking("think-2", "Thinking hard", streaming = true, startedAt = 1_000), t.items.last())
    val after = TranscriptReducer.apply(t, ev("message.delta", """{"text":"Answer","turn_id":"t1"}"""), now = 13_500)
    val thought = after.items[2] as TranscriptItem.Thinking
    assertFalse(thought.streaming)
    assertEquals(12_500L, thought.durationMillis)
  }

  @Test
  fun reasoningEndsWithATool() {
    var t = TranscriptReducer.apply(base, ev("reasoning.delta", """{"text":"Plan"}"""), now = 0)
    t = TranscriptReducer.apply(t, ev("tool.generating", """{"name":"terminal"}"""), now = 2_000)
    assertEquals(2_000L, (t.items[2] as TranscriptItem.Thinking).durationMillis)
  }

  @Test
  fun thinkingDurations() {
    assertEquals("1s", io.github.rashkash103.hermes.ui.components.formatThinkingDuration(200))
    assertEquals("42s", io.github.rashkash103.hermes.ui.components.formatThinkingDuration(42_900))
    assertEquals("2m 5s", io.github.rashkash103.hermes.ui.components.formatThinkingDuration(125_000))
  }

  @Test
  fun submitFailureRemovesPendingMessage() {
    val t = TranscriptReducer.submitFailed(TranscriptReducer.localSubmit(base, "c1", "hi"), "c1", "offline")
    assertTrue(t.items.none { it is User && it.pending })
    assertTrue((t.items.last() as TranscriptItem.Notice).isError)
    assertFalse(t.running)
  }

  @Test
  fun titleAndErrorEvents() {
    val t = base.apply(
      ev("session.title", """{"session_id":"s1","title":"Renamed"}""", seq = null),
      ev("error", """{"message":"provider down"}""", seq = null),
    )
    assertEquals("Renamed", t.title)
    assertEquals("provider down", (t.items.last() as TranscriptItem.TurnFailure).message)
  }

  @Test
  fun unknownEventsAreHarmless() {
    assertEquals(base.items, base.apply(ev("pet.changed", """{"mood":"happy"}""")).items)
  }

  @Test
  fun sudoAndSecretRequestsOpenCardsAndRequestCancelClosesThem() {
    val snap = TranscriptReducer.fromSnapshot(
      obj(
        """{"session_id":"s1","messages":[],"running":true,"execution_generation":6,"revision":2,"last_sequence":10,
        "replay_epoch":"e1","info":{},"prompts":[],
        "open_requests":[{"id":"srq-1","method":"sudo","params":{"session_id":"s1","command":"apt install cowsay"}},
        {"id":"srq-0","method":"vault.unlock","params":{}}]}""",
      ),
    )
    val sudo = snap.items.single() as TranscriptItem.ValueRequest
    assertEquals(TranscriptItem.ValueRequest("request-srq-1", "srq-1", TranscriptItem.ValueRequest.Kind.Sudo, command = "apt install cowsay"), sudo)

    val params = obj("""{"session_id":"s1","env_var":"OPENWEATHER_API_KEY","prompt":"For the weather tool."}""")
    var t = TranscriptReducer.serverRequest(snap, "srq-2", "secret", params)
    // The same request again (a replay), and one for another thread: nothing new.
    t = TranscriptReducer.serverRequest(t, "srq-2", "secret", params)
    t = TranscriptReducer.serverRequest(t, "srq-3", "sudo", obj("""{"session_id":"s2","command":"x"}"""))
    val secret = t.items.filterIsInstance<TranscriptItem.ValueRequest>().single { it.requestId == "srq-2" }
    assertEquals("OPENWEATHER_API_KEY", secret.envVar)
    assertEquals(2, t.items.size)

    t = t.apply(ev("request.cancel", """{"id":"srq-1","method":"sudo","reason":"resolved"}"""))
    assertEquals(listOf(false, true), t.items.map { (it as TranscriptItem.ValueRequest).open })
  }
}
