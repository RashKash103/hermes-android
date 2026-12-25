package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.Contract
import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EventCatalogTest {
  private val contractEvents: Set<String> by lazy {
    val doc = GatewayJson.parseToJsonElement(Contract.file("upstream/hermes/gateway-contract.openrpc.json").readText()).jsonObject
    doc.getValue("x-notifications").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }.toSet()
  }

  /** On the authority stream but not in the contract (docs/spikes/events.md §4). */
  private val outsideContract = setOf(
    "approval.request", "approval.settled", "clarify.request", "clarify.settled",
    "session.replay_gap", "agent.step", "session.updated", "session.tools_changed",
  )

  @Test
  fun everyContractEventHasADecision() {
    val missing = contractEvents - EventCatalog.events.keys
    assertTrue("Decide what the app does with: $missing (docs/spikes/events.md)", missing.isEmpty())
  }

  @Test
  fun nothingInTheCatalogIsMadeUp() {
    assertEquals(outsideContract, EventCatalog.events.keys - contractEvents)
  }

  @Test
  fun pluginEventsAreKept() {
    assertNotNull(EventCatalog.handlingOf("plugin.kanban.moved"))
    assertEquals(EventCatalog.Where.Thread, EventCatalog.handlingOf("plugin.card")?.where)
    assertEquals(null, EventCatalog.handlingOf("plugin.x"))
  }

  /**
   * Every event the catalog says changes the thread does so: given a minimal payload it isn't a
   * no-op. Guards against a catalog entry with no reducer case behind it.
   */
  @Test
  fun threadEventsReachTheReducer() {
    val base = Transcript(sessionId = "s1", turnId = "t1", turnComplete = false, running = true)
      .let { TranscriptReducer.apply(it, GatewayEvent("tool.start", "s1", obj("""{"tool_call_id":"c1","name":"x"}"""), 1, "e", 1)) }
      .let { TranscriptReducer.apply(it, GatewayEvent("connection.request", "s1", obj("""{"op_id":"o1","seq":1,"targets":[]}"""), 2, "e", 1)) }
    val payloads = mapOf(
      "message.start" to """{"turn_id":"t2"}""",
      "message.delta" to """{"text":"a","turn_id":"t1","segment":0,"offset":0}""",
      "message.interim" to """{"text":"a","already_streamed":false,"turn_id":"t1","segment":0}""",
      "message.complete" to """{"text":"done","status":"complete"}""",
      "reasoning.delta" to """{"text":"hm"}""",
      "reasoning.available" to """{"text":"hm"}""",
      "thinking.delta" to """{"text":"waiting"}""",
      "tool.generating" to """{"name":"x"}""",
      "tool.start" to """{"tool_call_id":"c2","name":"y"}""",
      "tool.progress" to """{"tool_call_id":"c1","progress":1,"total":2}""",
      "tool.complete" to """{"tool_call_id":"c1","result":"ok"}""",
      "tool.output_risk" to """{"tool_call_id":"c1","risk":"high"}""",
      "todo.updated" to """{"todos":[{"id":"1","content":"a","status":"pending"}],"revision":1}""",
      "subagent.spawn_requested" to """{"subagent_id":"a","goal":"g"}""",
      "subagent.start" to """{"subagent_id":"a","goal":"g"}""",
      "subagent.tool" to """{"subagent_id":"a","tool_name":"x"}""",
      "subagent.progress" to """{"subagent_id":"a","text":"x"}""",
      "subagent.thinking" to """{"subagent_id":"a","text":"x"}""",
      "subagent.complete" to """{"subagent_id":"a","status":"completed"}""",
      "moa.progress" to """{"refs_done":0,"refs_total":2}""",
      "moa.reference" to """{"label":"a","text":"b","index":0,"count":2}""",
      "moa.phase" to """{"phase":"aggregator"}""",
      "moa.aggregating" to """{"aggregator":"m"}""",
      "background.complete" to """{"task_id":"b1","text":"done"}""",
      "btw.complete" to """{"task_id":"b2","text":"done","question":"q"}""",
      "connection.request" to """{"op_id":"o2","seq":1,"targets":[]}""",
      "connection.update" to """{"op_id":"o1","seq":2,"settled":true}""",
      "approval.cancelled" to """{"session_id":"s1"}""",
      "plugin.card" to """{"plugin_id":"p","card_id":"c","text":"hi"}""",
      "review.summary" to """{"text":"saved"}""",
      "notice" to """{"message":"note"}""",
      "error" to """{"message":"bad"}""",
      "agent.print" to """{"text":"line"}""",
      "status.update" to """{"kind":"goal","text":"Working on it"}""",
      "message.reaction" to """{"row_id":5,"reactions":[{"emoji":"👍","author":"agent"}],"role":"assistant"}""",
      "reaction" to """{"kind":"vibe"}""",
      "preview.open" to """{"url":"https://example.com","label":"x"}""",
      "preview.close" to """{"url":""}""",
      "pane.reveal" to """{"pane":"terminal"}""",
      "session.info" to """{"title":"New"}""",
      "session.title" to """{"title":"New"}""",
      "session.usage" to """{"usage":{"input":1,"output":2,"total":3,"calls":1}}""",
      "session.control.update" to """{"control":{"goal":{"title":"Ship","status":"active"},"revision":"r1"}}""",
      "session.reclaimed" to """{"session_id":"s1"}""",
      "session.resume_progress" to """{"status":"loading"}""",
      "prompt.suggestion" to """{"text":"next?","turn_id":"t1"}""",
      "notification.show" to """{"text":"hi","key":"k"}""",
      "notification.clear" to """{"key":"k"}""",
      "agent.terminal.output" to """{"process_id":"p1","chunk":"out"}""",
      "terminal.close" to """{"process_id":"p1"}""",
      "approval.request" to """{"kind":"approval","prompt_id":"p","command":"x"}""",
      "approval.settled" to """{"prompt_id":"p"}""",
      "clarify.request" to """{"kind":"clarify","prompt_id":"q","question":"x"}""",
      "clarify.settled" to """{"prompt_id":"q"}""",
      "session.replay_gap" to """{}""",
      "agent.step" to """{"iteration":2}""",
      "session.tools_changed" to """{}""",
    )
    // Events whose effect needs state set up by an earlier one.
    val needsSetup = mapOf(
      "approval.settled" to "approval.request",
      "clarify.settled" to "clarify.request",
      "notification.clear" to "notification.show",
      "terminal.close" to "agent.terminal.output",
      "preview.close" to "preview.open",
      "message.reaction" to "message.complete",
      "approval.cancelled" to "approval.request",
    )
    var seq = 10L
    fun ev(type: String) = GatewayEvent(type, "s1", obj(payloads.getValue(type)), ++seq, "e", 1)
    val handled = EventCatalog.events.filterValues { it.where == EventCatalog.Where.Thread || it.where == EventCatalog.Where.ThreadState }.keys
    for (type in handled) {
      if (type == "request.cancel") continue
      assertTrue("no test payload for $type", type in payloads)
      var before = needsSetup[type]?.let { setup ->
        var t = TranscriptReducer.apply(base, ev(setup))
        if (type == "message.reaction") t = TranscriptReducer.apply(t, GatewayEvent("message.complete", "s1", obj("""{"text":"x","status":"complete","persisted_turn":{"final_assistant_row_id":5}}"""), ++seq, "e", 1))
        t
      } ?: base
      before = before.copy(lastSequence = 0)
      val after = TranscriptReducer.apply(before, ev(type)).copy(lastSequence = 0, replayEpoch = before.replayEpoch)
      assertTrue("$type changed nothing", after != before)
    }
  }

  @Test
  fun appEventsReachGlobalEvents() {
    val payloads = mapOf(
      "skin.changed" to """{"name":"ares","colors":{"primary":"#aa3322"}}""",
      "setup.ready" to """{"ok":false,"error":"no provider"}""",
      "free_tier.challenge" to """{"url":"https://portal.example/check","message":"Check"}""",
      "display.status" to """{"running":true}""",
      "display.lease" to """{"lease":{"holder":"human"}}""",
      "skills.changed" to "{}",
      "cron.changed" to "{}",
      "platforms.changed" to "{}",
      "pairing.changed" to "{}",
      "provider.auth.changed" to """{"provider":"nous","provider_label":"Nous Portal","status":"stale","cli_command":"hermes auth add nous","checked_at":1.0}""",
    )
    // These reload screens through their own subscriptions (ThreadListViewModel, the model picker).
    val elsewhere = setOf("sessions.changed", "projects.changed", "model_catalog.changed")
    for ((type, handling) in EventCatalog.events) {
      if (handling.where != EventCatalog.Where.App || type in elsewhere) continue
      val p = payloads[type] ?: error("no test payload for $type")
      val s = GlobalEvents.reduce(GlobalState(), GatewayEvent(type, "", obj(p), null, null, null))
      assertTrue("$type changed nothing", s != GlobalState())
    }
  }

  private fun obj(json: String): JsonObject = GatewayJson.parseToJsonElement(json).jsonObject
}
