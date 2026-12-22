package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.data.TranscriptItem.Assistant
import io.github.rashkash103.hermes.data.TranscriptItem.User
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The events beyond the basic turn: payload shapes from docs/spikes/events.md. */
class TranscriptEventsTest {
  private fun obj(json: String): JsonObject = GatewayJson.parseToJsonElement(json).jsonObject

  private var seq = 0L

  private fun ev(type: String, payload: String = "{}", session: String = "s1") = GatewayEvent(type, session, obj(payload), ++seq, "e", 1)

  private fun Transcript.apply(vararg events: GatewayEvent) = events.fold(this) { t, e -> TranscriptReducer.apply(t, e, now = 0) }

  private val base = Transcript(sessionId = "s1")

  private fun started() = base.apply(ev("message.start", """{"turn_id":"t1"}"""))

  private inline fun <reified T : TranscriptItem> Transcript.only(): T = items.filterIsInstance<T>().single()

  // --- Streaming ---

  @Test
  fun replayedDeltasAreTrimmedByOffset() {
    val t = started().apply(
      ev("message.delta", """{"text":"Hello","turn_id":"t1","segment":0,"offset":0}"""),
      // A reconnect replays from an earlier offset: only " world" is new.
      ev("message.delta", """{"text":"llo world","turn_id":"t1","segment":0,"offset":2}"""),
      ev("message.delta", """{"text":"Hello","turn_id":"t1","segment":0,"offset":0}"""),
    )
    assertEquals("Hello world", t.only<Assistant>().text)
  }

  @Test
  fun nullTextClosesTheBubbleAndInterimSealsTheSegment() {
    var t = started().apply(
      ev("message.delta", """{"text":"Let me check.","turn_id":"t1","segment":0,"offset":0}"""),
      ev("message.delta", """{"text":null,"turn_id":"t1","segment":0}"""),
    )
    assertFalse(t.only<Assistant>().streaming)
    t = t.apply(
      ev("message.interim", """{"text":"Let me check.","already_streamed":true,"turn_id":"t1","segment":0}"""),
      // A replayed seal of the same segment changes nothing.
      ev("message.interim", """{"text":"Let me check.","already_streamed":true,"turn_id":"t1","segment":0}"""),
      ev("message.delta", """{"text":"Found it.","turn_id":"t1","segment":1,"offset":0}"""),
      // A stale delta from segment 0 is dropped.
      ev("message.delta", """{"text":"late","turn_id":"t1","segment":0,"offset":13}"""),
    )
    assertEquals(listOf("Let me check.", "Found it."), t.items.filterIsInstance<Assistant>().map { it.text })
  }

  @Test
  fun interimWithUnstreamedTextAddsCommentary() {
    val t = started().apply(ev("message.interim", """{"text":"I'll look at the logs first.","already_streamed":false,"turn_id":"t1","segment":0}"""))
    assertEquals("I'll look at the logs first.", t.only<Assistant>().text)
    assertEquals(StreamCursor("t1", 1, 0), t.cursor)
  }

  @Test
  fun repeatedStartForTheOpenTurnKeepsTheCursor() {
    val t = started().apply(
      ev("message.delta", """{"text":"abc","turn_id":"t1","segment":0,"offset":0}"""),
      ev("message.start", """{"turn_id":"t1"}"""),
      ev("message.delta", """{"text":"abc","turn_id":"t1","segment":0,"offset":0}"""),
    )
    assertEquals("abc", t.only<Assistant>().text)
  }

  @Test
  fun automationTurnSaysWhatStartedIt() {
    val t = base.apply(ev("message.start", """{"turn_id":"t9","display_kind":"process_complete","display_text":"Build finished"}"""))
    assertEquals("Build finished", t.only<TranscriptItem.Notice>().text)
  }

  @Test
  fun completeAssignsRowIdsUsageAndWarnings() {
    val t = TranscriptReducer.localSubmit(base, "c1", "hi").apply(
      ev("message.start", """{"turn_id":"t1"}"""),
      ev("message.delta", """{"text":"Hey","turn_id":"t1","segment":0,"offset":0}"""),
      ev(
        "message.complete",
        """{"text":"Hey","status":"complete","warning":"Context nearly full",
        "usage":{"input":10,"output":5,"total":15,"calls":1,"context_percent":91},
        "persisted_turn":{"row_ids":[7,8],"user_row_id":7,"final_assistant_row_id":8}}""",
      ),
    )
    assertEquals(7L, t.only<User>().rowId)
    assertEquals(8L, t.only<Assistant>().rowId)
    assertEquals(91, t.usage?.contextPercent)
    assertEquals(NoticeTone.Warning, t.only<TranscriptItem.Notice>().tone)
    assertTrue(t.turnComplete)
  }

  @Test
  fun reusedResponseAddsNoText() {
    val t = started().apply(ev("message.complete", """{"text":"Same as before","status":"complete","response_reused":true}"""))
    assertTrue(t.items.none { it is Assistant })
  }

  @Test
  fun usageLimitFailureOffersOtherModels() {
    val t = started().apply(
      ev(
        "message.complete",
        """{"status":"error","error":"limit","error_surface":{"layer":"provider","code":"usage_limit","retryable":false,
        "billing_url":"https://portal.example/billing","usage_limit":{"message":"You hit your daily limit.","resets_at_ms":1700000000000,
        "suggestions":[{"model":"other/mini","label":"Mini","provider":"other","note":"free"}]}}}""",
      ),
    )
    val f = t.only<TranscriptItem.TurnFailure>()
    assertEquals("You hit your daily limit.", f.message)
    assertEquals(1_700_000_000_000L, f.resetsAtMillis)
    assertEquals(listOf(ModelSuggestion("other/mini", "Mini", "other", "free")), f.suggestions)
    assertEquals("https://portal.example/billing", f.billingUrl)
  }

  @Test
  fun reasoningAvailableReplacesUnlessReplyBegan() {
    var t = started().apply(ev("reasoning.delta", """{"text":"partial"}"""), ev("reasoning.available", """{"text":"The whole thought."}"""))
    assertEquals("The whole thought.", t.only<TranscriptItem.Thinking>().text)
    t = t.apply(ev("message.delta", """{"text":"Answer","turn_id":"t1","segment":0,"offset":0}"""), ev("reasoning.available", """{"text":"Later"}"""))
    assertEquals(2, t.items.count { it is TranscriptItem.Thinking })
  }

  @Test
  fun workingStatusComesAndGoes() {
    var t = started().apply(ev("thinking.delta", """{"text":"(⚔) forging..."}"""), ev("agent.step", """{"iteration":3}"""))
    assertEquals("(⚔) forging...", t.thinking)
    assertEquals(3, t.step)
    // Hermes clears its phrase when the model call returns, not when text starts.
    t = t.apply(ev("message.delta", """{"text":"a","turn_id":"t1","segment":0,"offset":0}"""))
    assertEquals("(⚔) forging...", t.thinking)
    t = t.apply(ev("thinking.delta", """{"text":""}"""))
    assertNull(t.thinking)
    assertNull(t.status)
    t = t.apply(ev("status.update", """{"kind":"compacting","text":"Compacting…"}"""))
    assertTrue(t.compacting)
    t = t.apply(ev("message.complete", """{"status":"complete"}"""))
    assertFalse(t.compacting)
    assertNull(t.step)
  }

  // --- Tools ---

  @Test
  fun toolProgressDiffLabelsAndTodos() {
    var t = started().apply(
      ev("tool.start", """{"tool_call_id":"c1","tool_name":"patch","labels":[{"kind":"app","app":"GitHub","action":"open PR","emoji":"🐙"}]}"""),
      ev("tool.progress", """{"tool_id":"c1","progress":3,"total":4,"message":"Uploading"}"""),
    )
    var tool = t.only<TranscriptItem.Tool>()
    assertEquals(0.75f, tool.progress!!.fraction!!, 1e-6f)
    assertEquals("GitHub · open PR", tool.labels.single().text)
    t = t.apply(
      ev(
        "tool.complete",
        """{"tool_call_id":"c1","result":{"output":"big","truncated":true},"inline_diff":"--- a\n+++ b\n-x\n+y",
        "todos":[{"id":"1","content":"Patch","status":"completed"},{"id":"2","content":"Test","status":"in_progress"},{"id":"3","content":"","status":"pending"}],"revision":4}""",
      ),
    )
    tool = t.only()
    assertNull(tool.progress)
    assertEquals("big", tool.output)
    assertTrue(tool.truncated)
    assertTrue(tool.diff!!.startsWith("--- a"))
    assertEquals(listOf("Patch", "Test"), t.todos!!.items.map { it.content })
    assertEquals("Test", t.todos!!.active?.content)
  }

  @Test
  fun olderTodoRevisionsAndTheEmptySentinelAreIgnored() {
    var t = base.apply(ev("todo.updated", """{"todos":[{"id":"1","content":"A","status":"pending"}],"revision":5}"""))
    t = t.apply(ev("todo.updated", """{"todos":[{"id":"1","content":"Old","status":"pending"}],"revision":4}"""), ev("todo.updated", """{"todos":[],"revision":0}"""))
    assertEquals("A", t.todos!!.items.single().content)
  }

  // --- Agents ---

  @Test
  fun subagentsNestUnderOneCard() {
    val t = started().apply(
      ev("subagent.spawn_requested", """{"subagent_id":"a","delegation_id":"d1","goal":"Read docs","task_index":0,"task_count":2}"""),
      ev("subagent.spawn_requested", """{"subagent_id":"b","delegation_id":"d1","goal":"Run tests","task_index":1,"task_count":2}"""),
      ev("subagent.start", """{"subagent_id":"a","goal":"Read docs"}"""),
      ev("subagent.tool", """{"subagent_id":"a","tool_name":"read_file","tool_preview":"README.md"}"""),
      ev("subagent.start", """{"subagent_id":"a1","parent_id":"a","delegation_id":"d2","goal":"Summarise"}"""),
      ev("subagent.complete", """{"subagent_id":"a","status":"completed","summary":"Done","duration_seconds":4.5,"files_read":["README.md"]}"""),
    )
    val card = t.only<TranscriptItem.Subagents>()
    assertEquals(listOf("a", "b", "a1"), card.agents.map { it.id })
    val a = card.agents[0]
    assertEquals("completed", a.status)
    assertEquals(listOf("read_file  README.md"), a.tools)
    assertEquals(listOf("README.md"), a.filesRead)
    assertEquals("a", card.agents[2].parentId)
    assertEquals("queued", card.agents[1].status)
  }

  @Test
  fun subagentWithoutIdUsesTheFallbackKey() {
    val t = started().apply(
      ev("subagent.start", """{"goal":"Look","task_index":0}"""),
      ev("subagent.complete", """{"goal":"Look","task_index":0,"status":"failed"}"""),
    )
    assertEquals("failed", t.only<TranscriptItem.Subagents>().agents.single().status)
  }

  @Test
  fun mixtureOfAgentsInOrder() {
    val t = started().apply(
      ev("moa.progress", """{"label":"refs","refs_done":0,"refs_total":2}"""),
      ev("moa.reference", """{"label":"gpt","text":"A","index":0,"count":2}"""),
      ev("moa.reference", """{"label":"claude","text":"B","index":1,"count":2}"""),
      ev("moa.phase", """{"phase":"aggregator"}"""),
      ev("moa.aggregating", """{"aggregator":"opus"}"""),
    )
    val moa = t.only<TranscriptItem.MixtureOfAgents>()
    assertEquals(listOf("gpt", "claude"), moa.references.map { it.label })
    assertEquals(2, moa.done)
    assertTrue(moa.aggregating)
    assertEquals("opus", moa.aggregator)
  }

  // --- Cards, reactions, previews ---

  @Test
  fun pluginCardsAreImmutableAndStoredCopiesWin() {
    val stored = TranscriptReducer.fromSnapshot(
      obj(
        """{"session_id":"s1","display_messages":[{"role":"user","text":"Stored text","row_id":3,"display_kind":"plugin_card",
        "display_metadata":{"plugin_card":{"plugin_id":"wisdom","card_id":"c1","directive":{"name":"wisdom-share","attrs":{"id":"x","n":2}}}}}]}""",
      ),
    )
    val card = stored.only<TranscriptItem.PluginCard>()
    assertEquals("wisdom-share", card.directive)
    assertEquals(mapOf("id" to "x"), card.attrs)
    val t = stored.apply(
      ev("plugin.card", """{"plugin_id":"wisdom","card_id":"c1","text":"Live text"}"""),
      ev("plugin.wisdom.vote", """{"card_id":"c1","votes":3}"""),
    )
    assertEquals("Stored text", t.only<TranscriptItem.PluginCard>().text)
    assertEquals(obj("""{"card_id":"c1","votes":3}"""), t.pluginState["wisdom.vote"])
  }

  @Test
  fun reactionsMatchRowIdThenRole() {
    var t = TranscriptReducer.localSubmit(base, "c1", "thanks!").apply(
      ev("message.start", """{"turn_id":"t1"}"""),
      ev("message.complete", """{"text":"Any time","status":"complete","persisted_turn":{"final_assistant_row_id":9}}"""),
      ev("message.reaction", """{"row_id":9,"reactions":[{"emoji":"👍","author":"user"}],"role":"assistant"}"""),
      ev("message.reaction", """{"row_id":12,"reactions":[{"emoji":"❤️","author":"agent"}],"role":"user"}"""),
      ev("reaction", """{"kind":"vibe"}"""),
    )
    assertEquals(listOf(Reaction("👍", byAgent = false)), t.only<Assistant>().reactions)
    val user = t.only<User>()
    assertEquals(listOf(Reaction("❤️", byAgent = true)), user.reactions)
    assertEquals(12L, user.rowId)
    assertEquals(1, t.vibes)
  }

  @Test
  fun previewsOpenAndClose() {
    var t = base.apply(
      ev("preview.open", """{"url":"https://example.com","label":"Site"}"""),
      ev("preview.open", """{"url":"https://example.com","label":"Site"}"""),
      ev("preview.open", """{"url":"http://localhost:3000","label":"Dev"}"""),
    )
    assertEquals(2, t.items.count { it is TranscriptItem.Preview })
    t = t.apply(ev("preview.close", """{"url":"https://example.com"}"""))
    assertEquals(listOf(false, true), t.items.filterIsInstance<TranscriptItem.Preview>().map { it.open })
    t = t.apply(ev("preview.close", """{"url":""}"""))
    assertTrue(t.items.filterIsInstance<TranscriptItem.Preview>().none { it.open })
  }

  @Test
  fun sideResults() {
    val t = base.apply(
      ev("btw.complete", """{"task_id":"b1","question":"What's the date?","text":"Friday"}"""),
      ev("btw.complete", """{"task_id":"b1","question":"What's the date?","text":"Friday"}"""),
      ev("background.complete", """{"task_id":"bg1","text":"Deployed"}"""),
    )
    assertEquals(listOf(SideKind.Btw, SideKind.Background), t.items.filterIsInstance<TranscriptItem.SideResult>().map { it.kind })
  }

  @Test
  fun aSideQuestionsAnswerReplacesItsWaitingCard() {
    val asked = base.copy(items = base.items + TranscriptItem.SideResult("side-b9", SideKind.Btw, "b9", "Which branch?", "", pending = true))
    val t = asked.apply(ev("btw.complete", """{"task_id":"b9","question":"Which branch?","text":"release/1.2"}"""))
    val side = t.items.filterIsInstance<TranscriptItem.SideResult>().single()
    assertEquals(false, side.pending)
    assertEquals("release/1.2", side.text)
    assertEquals(asked.items.size, t.items.size)
  }

  @Test
  fun aReplyKeepsStreamingAboveASideAnswer() {
    var t = base.apply(ev("message.delta", """{"text":"Still ","turn_id":"t1","segment":0}"""))
    t = t.copy(items = t.items + TranscriptItem.SideResult("side-b1", SideKind.Btw, "b1", "Which branch?", "", pending = true))
    t = t.apply(ev("message.delta", """{"text":"writing","turn_id":"t1","segment":0}"""))
    assertEquals(listOf("Still writing"), t.items.filterIsInstance<TranscriptItem.Assistant>().map { it.text })
    assertTrue(t.items.last() is TranscriptItem.SideResult)
  }

  @Test
  fun connectionsApplyOnlyNewerSequences() {
    var t = base.apply(
      ev(
        "connection.request",
        """{"op_id":"o1","seq":1,"deadline_at":100.5,"targets":[{"name":"github","kind":"connector","action":"connect","state":"pending","connect_url":"https://github.com/login"},
        {"name":"evil","kind":"mcp","action":"install","state":"pending","connect_url":"javascript:alert(1)"}]}""",
      ),
    )
    var c = t.only<TranscriptItem.Connection>()
    assertEquals(100_500L, c.deadlineAtMillis)
    assertEquals("https://github.com/login", c.targets[0].connectUrl)
    assertNull(c.targets[1].connectUrl)
    t = t.apply(
      ev("connection.update", """{"op_id":"o1","seq":3,"targets":[{"name":"github","state":"connected"}],"settled":true,"settled_by":"all_resolved"}"""),
      ev("connection.update", """{"op_id":"o1","seq":2,"targets":[{"name":"github","state":"pending"}],"settled":false}"""),
    )
    c = t.only()
    assertTrue(c.settled)
    assertEquals("connected", c.targets.single().state)
  }

  // --- Session state ---

  @Test
  fun controlNotificationsProcessesAndSuggestions() {
    var t = started().apply(
      ev("session.control.update", """{"control":{"goal":{"title":"Ship v1","status":"active","turns_used":2,"max_turns":10},"loop":{"prompt":"check CI","status":"active","interval_seconds":600},"revision":"r2"}}"""),
      ev("notification.show", """{"text":"Saved","level":"success","kind":"ttl","ttl_ms":3000,"key":"save"}"""),
      ev("notification.show", """{"text":"Saved again","level":"success","kind":"ttl","key":"save"}"""),
      ev("agent.terminal.output", """{"process_id":"p1","chunk":"npm "}"""),
      ev("agent.terminal.output", """{"process_id":"p1","chunk":"test"}"""),
      ev("terminal.close", """{"process_id":"p1"}"""),
      ev("prompt.suggestion", """{"text":"Run the tests?","turn_id":"t1"}"""),
    )
    assertEquals("Ship v1", t.control!!.goal!!.title)
    assertEquals(600L, t.control!!.loop!!.intervalSeconds)
    // As Hermes sends them: float intervals, and a self-paced loop's 0.0.
    val floats = started().apply(
      ev("session.control.update", """{"control":{"loop":{"prompt":"a","status":"active","mode":"interval","interval_seconds":3600.0},"heartbeat":{"prompt":"b","status":"active","interval_seconds":900.0},"revision":"f"}}"""),
    )
    assertEquals(3600L, floats.control!!.loop!!.intervalSeconds)
    assertEquals(900L, floats.control!!.heartbeat!!.intervalSeconds)
    val selfPaced = started().apply(
      ev("session.control.update", """{"control":{"loop":{"prompt":"a","status":"active","mode":"self_paced","interval_seconds":0.0},"revision":"s"}}"""),
    )
    assertNull(selfPaced.control!!.loop!!.intervalSeconds)
    assertEquals(listOf("Saved again"), t.notifications.map { it.text })
    assertEquals(ProcessOutput("p1", "npm test", open = false), t.processes["p1"])
    // The suggestion waits for the turn to finish, then clears when a new one starts.
    assertNull(t.liveSuggestion)
    t = t.apply(ev("message.complete", """{"status":"complete"}"""))
    assertEquals("Run the tests?", t.liveSuggestion?.text)
    t = t.apply(ev("message.start", """{"turn_id":"t2"}"""))
    assertNull(t.liveSuggestion)
    t = t.apply(ev("notification.clear", """{"key":"save"}"""), ev("session.control.update", """{"control":{"revision":"r3"}}"""))
    assertTrue(t.notifications.isEmpty())
    assertNull(t.control)
  }

  @Test
  fun sessionInfoAndGaps() {
    var t = base.apply(ev("session.info", """{"title":"Garden","model":"m","provider":"p","cwd":"/work","branch":"main","revision":4,"execution_generation":2}"""))
    assertEquals("Garden", t.title)
    assertEquals("/work", t.cwd)
    assertEquals("main", t.branch)
    assertEquals(4L, t.revision)
    t = t.apply(ev("session.reclaimed", """{"session_id":"other"}"""))
    assertFalse(t.replayGap)
    t = t.apply(ev("session.replay_gap"))
    assertTrue(t.replayGap)
  }

  @Test
  fun paneRevealIsConsumedOnce() {
    val t = base.apply(ev("pane.reveal", """{"pane":"terminal"}"""))
    assertEquals("terminal", t.reveal)
    assertNull(TranscriptReducer.revealed(t).reveal)
  }

  @Test
  fun statusKinds() {
    val t = started().apply(
      ev("status.update", """{"kind":"fallback","text":"Switched to backup model"}"""),
      ev("status.update", """{"kind":"warn","text":"Rate limited, retrying"}"""),
      ev("agent.print", """{"text":"step 1"}"""),
      ev("review.summary", """{"text":"Memory updated"}"""),
    )
    assertEquals(listOf(NoticeTone.Fallback, NoticeTone.Memory), t.items.filterIsInstance<TranscriptItem.Notice>().map { it.tone })
    assertEquals(listOf("Rate limited, retrying", "step 1"), t.only<TranscriptItem.Activity>().lines)
  }

  @Test
  fun approvalsCancelledOnlyForThisSession() {
    var t = base.apply(ev("approval.request", """{"kind":"approval","prompt_id":"p1","command":"rm"}"""))
    t = t.apply(ev("approval.cancelled", """{"session_id":"elsewhere"}"""))
    assertTrue(t.only<TranscriptItem.Approval>().open)
    t = t.apply(ev("approval.cancelled", """{"session_id":"s1"}"""))
    assertFalse(t.only<TranscriptItem.Approval>().open)
  }

  @Test
  fun broadcastsBelongToTheApp() {
    assertEquals(base, base.apply(ev("message.delta", """{"text":"x"}""", session = "")))
  }

  // --- History ---

  @Test
  fun historyRowsKeepTheirKinds() {
    val t = TranscriptReducer.fromSnapshot(
      obj(
        """{"session_id":"s1","display_messages":[
        {"role":"user","text":"go","row_id":1,"display_metadata":{"reactions":[{"emoji":"🔥","author":"agent"}]}},
        {"role":"user","text":"also do X","row_id":2,"display_kind":"steer"},
        {"role":"user","text":"raw","row_id":3,"display_kind":"process_complete","display_metadata":{"display_text":"Build finished"}},
        {"role":"user","text":"","row_id":4,"display_kind":"model_switch","display_metadata":{"display_text":"Switched to Opus"}},
        {"role":"assistant","text":"","row_id":5,"display_metadata":{"error":"Failed","error_surface":{"code":"x","retryable":true}}}],
        "todo_state":{"todos":[{"id":"1","content":"A","status":"pending"}],"revision":2},
        "pending_connection":{"op_id":"o1","seq":4,"targets":[{"name":"gh","state":"pending"}]},
        "info":{"cwd":"/w","branch":"dev"}}""",
      ),
    )
    assertEquals(listOf(Reaction("🔥", byAgent = true)), (t.items[0] as User).reactions)
    assertTrue((t.items[1] as User).steer)
    assertEquals("Build finished", (t.items[2] as TranscriptItem.Notice).text)
    assertEquals(NoticeTone.Model, (t.items[3] as TranscriptItem.Notice).tone)
    assertTrue((t.items[4] as TranscriptItem.TurnFailure).retryable)
    assertEquals("o1", (t.items[5] as TranscriptItem.Connection).opId)
    assertEquals(2L, t.todos!!.revision)
    assertEquals("dev", t.branch)
  }
}
