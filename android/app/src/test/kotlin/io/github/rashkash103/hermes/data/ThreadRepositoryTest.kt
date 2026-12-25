package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.bool
import io.github.rashkash103.hermes.core.rpc.long
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.ServerRequest
import io.github.rashkash103.hermes.core.rpc.string
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ThreadRepositoryTest {
  /** A scripted gateway: each method answers from [handlers]; calls are recorded. */
  class FakeGateway : Gateway {
    override val state = MutableStateFlow<ConnectionState>(ConnectionState.Connected)
    override val events = MutableSharedFlow<GatewayEvent>(extraBufferCapacity = 64)
    override val serverRequests = MutableSharedFlow<ServerRequest>(extraBufferCapacity = 8)
    // Thread-safe: code under test may call from several threads at once (e.g. two forms checking).
    val declined: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
    override fun decline(request: ServerRequest) {
      declined += request.id
    }
    override val connectedCount = MutableStateFlow(1)
    val calls: MutableList<Pair<String, JsonObject>> = java.util.concurrent.CopyOnWriteArrayList()
    val handlers: MutableMap<String, suspend (JsonObject) -> JsonElement> = java.util.concurrent.ConcurrentHashMap()

    override suspend fun call(method: String, params: JsonObject): JsonElement {
      calls += method to params
      val h = handlers[method] ?: throw RpcException(-32601, "unknown method: $method", null)
      return h(params)
    }

    fun reconnect() {
      connectedCount.value++
    }
  }

  private fun json(s: String): JsonElement = GatewayJson.parseToJsonElement(s)

  private fun event(type: String, payload: String, seq: Long, epoch: String = "e1") =
    GatewayEvent(type, "s1", json(payload).jsonObject, seq, epoch, 1)

  private fun snapshot(lastSeq: Long, epoch: String = "e1", messages: String = "[]") = json(
    """{"session_id":"s1","messages":$messages,"running":false,"execution_generation":1,"last_sequence":$lastSeq,"replay_epoch":"$epoch"}""",
  )

  private fun TestScope.repo(gw: FakeGateway, opened: MutableList<String> = mutableListOf()) =
    ThreadRepository(gw, backgroundScope) { opened += it }

  private val dirs = mutableListOf<java.io.File>()

  @org.junit.After fun removeFiles() = dirs.forEach { it.deleteRecursively() }

  private fun cache() = ThreadCache(java.nio.file.Files.createTempDirectory("threads").toFile().also(dirs::add))

  private fun thread(id: String, text: String, running: Boolean = false) = json(
    """{"session_id":"$id","display_messages":[{"role":"user","text":"$text","row_id":1}],"running":$running,"last_sequence":1,"info":{"title":"About $text"}}""",
  )

  private fun texts(r: ThreadRepository) = r.transcript.value?.items?.filterIsInstance<TranscriptItem.User>()?.map { it.text }

  @Test
  fun aThreadOpenedAgainShowsItsCopyUntilHermesAnswers() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
    var slow = false
    var words = "beans"
    gw.handlers["session.resume"] = { p -> if (slow) gate.await(); thread(p.string("session_id")!!, words) }
    val r = ThreadRepository(gw, backgroundScope, cache())
    r.open("a")
    runCurrent()
    r.open("b")
    runCurrent()
    slow = true
    words = "peas"
    r.open("a")
    runCurrent()
    val copy = r.transcript.value!!
    assertTrue(copy.cached)
    assertEquals("About beans", copy.title)
    assertEquals(listOf("beans"), texts(r))
    // Nothing is folded into the copy: Hermes' own has it.
    gw.events.emit(GatewayEvent("message.start", "a", json("{}").jsonObject, 9, "e1", 1))
    runCurrent()
    assertEquals(copy, r.transcript.value)

    gate.complete(Unit)
    runCurrent()
    assertEquals(false, r.transcript.value!!.cached)
    assertEquals(listOf("peas"), texts(r))
  }

  @Test
  fun aSlowAnswerForAThreadLeftDoesNotCoverTheNextOne() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
    gw.handlers["session.resume"] = { p ->
      val id = p.string("session_id")!!
      if (id == "a") gate.await()
      thread(id, id)
    }
    val r = ThreadRepository(gw, backgroundScope)
    r.open("a")
    runCurrent()
    r.open("b")
    runCurrent()
    gate.complete(Unit)
    runCurrent()
    assertEquals("b", r.transcript.value?.sessionId)
  }

  @Test
  fun copiesOutliveTheAppAndGoOnUnpairing() = runTest {
    val dir = java.nio.file.Files.createTempDirectory("threads").toFile().also(dirs::add)
    val t = TranscriptReducer.fromSnapshot(thread("a", "beans").jsonObject).let {
      it.copy(
        items = it.items + listOf(
          TranscriptItem.Tool("tool-1", "terminal", "ls", json("""{"command":"ls"}""").jsonObject, ToolStatus.Succeeded, "out", 1.0),
          TranscriptItem.Tool("tool-2", "terminal", "", null, ToolStatus.Running, null, null),
          TranscriptItem.Approval("p", "p", 1, "rm", "", listOf("once"), open = true),
          TranscriptItem.Assistant("x", "Half", streaming = true),
        ),
        running = true,
      )
    }
    ThreadCache(dir, now = { 1_700_000_000_000L }).put(t)
    val read = ThreadCache(dir).get("a")!!
    assertEquals(listOf("row-1", "tool-1", "x"), read.items.map { it.key })
    assertEquals(false, read.running)
    // With when it was kept, for "this phone's copy, from …" while offline.
    assertEquals(TranscriptReducer.forCache(t).copy(savedAt = 1_700_000_000_000L), read)

    // The list reads just the reply, from the file too, and nothing where there is no copy.
    val said = t.copy(sessionId = "said", running = false, items = listOf(TranscriptItem.Assistant("r", " Done.\nMore ", streaming = false)))
    ThreadCache(dir).put(said)
    // Shaped as Hermes shapes a listing's reply (Snippet.shaped): one line.
    assertEquals("Done. More", ThreadCache(dir).reply("said")?.text)
    assertEquals(null, ThreadCache(dir).reply("none"))

    // One this version can't read is as good as none.
    java.io.File(dir, "bad.json").writeText("""{"sessionId":"bad","items":[{"_item":"gone"}]}""")
    assertEquals(null, ThreadCache(dir).get("bad"))

    val again = ThreadCache(dir)
    again.get("a")
    again.clear()
    assertEquals(null, again.get("a"))
    assertEquals(null, ThreadCache(dir).get("a"))
  }

  @Test
  fun aSubgoalIsFencedToTheGoalShown() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { p -> thread(p.string("session_id")!!, "kept") }
    gw.handlers["session.control"] = { json("""{"control":{"goal":{"title":"Ship it","status":"active","subgoals":["Tests pass","Docs"],"created_at":1766620800.5}}}""") }
    val r = ThreadRepository(gw, backgroundScope)
    r.open("a")
    runCurrent()
    val goal = Payloads.control(json("""{"goal":{"title":"Ship it","status":"active","subgoals":[],"created_at":1766620800.5}}""").jsonObject)!!.goal!!
    assertEquals(1766620800.5, goal.createdAt!!, 0.0)
    assertEquals(null, r.addSubgoal("  Docs ", goal))
    val sent = gw.calls.last { it.first == "session.control" }.second
    assertEquals("subgoal.add", sent.string("action"))
    val args = sent["args"]!!.jsonObject
    assertEquals("Docs", args.string("text"))
    assertEquals("Ship it", args.string("expected_title"))
    assertEquals(1766620800.5, args["expected_created_at"].toString().toDouble(), 0.0)
    assertEquals(listOf("Tests pass", "Docs"), r.transcript.value!!.control!!.goal!!.subgoals)
  }

  @Test
  fun aWaitingMessageIsTakenBackOrSteeredInAndSaysIfTheRunStoppedFirst() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { p -> thread(p.string("session_id")!!, "kept", running = true) }
    var n = 0
    gw.handlers["prompt.submit"] = { json("""{"admission_id":"adm-${++n}","status":"queued"}""") }
    gw.handlers["prompt.cancel"] = { p -> json("""{"admission_id":"${p.string("admission_id")}","status":"terminal","outcome":"cancelled"}""") }
    gw.handlers["prompt.steer_queued"] = { p -> json("""{"admission_id":"${p.string("admission_id")}","status":"started"}""") }
    gw.handlers["prompt.receipt"] = { p -> json("""{"admission_id":"${p.string("admission_id")}","status":"terminal","outcome":"interrupted","steer_evidence":"needs_confirmation"}""") }
    val r = ThreadRepository(gw, backgroundScope)
    r.open("a")
    runCurrent()
    r.submit("never mind", waiting = true)
    r.submit("use the 2025 numbers", waiting = true)
    runCurrent()
    val waiting = { r.transcript.value!!.items.filterIsInstance<TranscriptItem.User>().filter { it.waiting } }
    assertEquals(listOf("adm-1", "adm-2"), waiting().map { it.admissionId })
    assertEquals(null, r.withdraw(waiting().first()))
    assertEquals(listOf("use the 2025 numbers"), waiting().map { it.text })
    val steered = waiting().single()
    assertEquals(null, r.steerWaiting(steered))
    val item = { r.transcript.value!!.items.first { it.key == steered.key } as TranscriptItem.User }
    assertTrue(item().steer)
    assertFalse(item().waiting)
    // The run stops before a reply: Hermes' evidence says so on the message.
    r.transcript.value!!.let { t -> gw.events.emit(io.github.rashkash103.hermes.core.rpc.GatewayEvent("message.complete", t.sessionId, json("""{"text":"","status":"interrupted"}""").jsonObject, 999, null, t.executionGeneration)) }
    runCurrent()
    assertEquals("adm-2", gw.calls.last { it.first == "prompt.receipt" }.second.string("admission_id"))
    assertTrue(item().steerNote!!.startsWith("The run stopped before Hermes answered"))
  }

  @Test
  fun aTemporaryThreadIsMarkedBeforeItStartsAndEndedWhenLeft() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.create"] = { snapshot(0) }
    gw.handlers["plugin.hermes-android.set_temporary"] = { p -> json("""{"temporary":"${p.string("session_id")}"}""") }
    gw.handlers["plugin.hermes-android.end_temporary"] = { p -> json("""{"deleted":"${p.string("session_id")}"}""") }
    gw.handlers["session.resume"] = { p -> thread(p.string("session_id")!!, "kept") }
    val dir = java.nio.file.Files.createTempDirectory("threads").toFile().also(dirs::add)
    val r = ThreadRepository(gw, backgroundScope, ThreadCache(dir))
    r.open(null)
    runCurrent()
    assertTrue(r.makeTemporary())
    assertEquals("s1", r.temporary.value)
    assertEquals("s1", gw.calls.last { it.first == "plugin.hermes-android.set_temporary" }.second.string("session_id"))

    // Opening another thread leaves it: Hermes deletes it, and the phone keeps no copy.
    r.open("b")
    runCurrent()
    assertEquals(null, r.temporary.value)
    assertEquals("s1", gw.calls.single { it.first == "plugin.hermes-android.end_temporary" }.second.string("session_id"))
    assertEquals(null, ThreadCache(dir).get("s1"))
    r.leaveTemporary() // nothing left to leave
    assertEquals(1, gw.calls.count { it.first == "plugin.hermes-android.end_temporary" })
  }

  @Test
  fun aThreadUnderWayCantBeMadeTemporary() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { p -> thread(p.string("session_id")!!, "hello") }
    val r = repo(gw)
    r.open("a")
    runCurrent()
    assertFalse(r.makeTemporary())
    assertTrue(gw.calls.none { it.first == "plugin.hermes-android.set_temporary" })
  }

  @Test
  fun aHermesWithoutThePluginSaysSo() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.create"] = { snapshot(0) }
    val r = repo(gw)
    r.open(null)
    runCurrent()
    assertFalse(r.makeTemporary())
    assertEquals(null, r.temporary.value)
    assertTrue(r.error.value!!.contains("plugin"))
  }

  @Test
  fun aTemporaryThreadLeftOfflineEndsOnTheNextConnect() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.create"] = { snapshot(0) }
    gw.handlers["plugin.hermes-android.set_temporary"] = { p -> json("""{"temporary":"${p.string("session_id")}"}""") }
    val r = repo(gw)
    r.open(null)
    runCurrent()
    assertTrue(r.makeTemporary())
    // No end_temporary handler: the call fails, as offline.
    r.leaveTemporary()
    runCurrent()
    gw.handlers["plugin.hermes-android.end_temporary"] = { p -> json("""{"deleted":"${p.string("session_id")}"}""") }
    gw.connectedCount.value++
    runCurrent()
    assertEquals(2, gw.calls.count { it.first == "plugin.hermes-android.end_temporary" })
    gw.connectedCount.value++
    runCurrent()
    assertEquals(2, gw.calls.count { it.first == "plugin.hermes-android.end_temporary" })
  }

  @Test
  fun createsNewSessionWithGuiSource() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.create"] = { snapshot(0) }
    val opened = mutableListOf<String>()
    val r = repo(gw, opened)
    r.open(null)
    runCurrent()
    assertEquals("session.create", gw.calls.single { it.first !in setOf("subagent.list", "process.list", "session.control.read") }.first)
    assertEquals("gui", gw.calls.single { it.first !in setOf("subagent.list", "process.list", "session.control.read") }.second.string("source"))
    assertEquals("s1", r.transcript.value?.sessionId)
    assertEquals(listOf("s1"), opened)
  }

  @Test
  fun asksForReasoningOnSessionsNotStartedAsGui() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    var source = "matrix"
    gw.handlers["session.resume"] = {
      json("""{"session_id":"s1","messages":[],"last_sequence":0,"replay_epoch":"e1","info":{"source":"$source"}}""")
    }
    gw.handlers["config.set"] = { json("""{"key":"show_reasoning","value":"1","scope":"session"}""") }
    repo(gw).open("s1")
    runCurrent()
    val set = gw.calls.single { it.first == "config.set" }.second
    assertEquals("s1", set.string("session_id"))
    assertEquals("show_reasoning", set.string("key"))
    assertEquals("on", set.string("value"))

    // A gui session shows reasoning already; an older gateway without the switch is fine too.
    source = "gui"
    gw.calls.clear()
    repo(gw).open("s1")
    runCurrent()
    assertTrue(gw.calls.none { it.first == "config.set" })
    source = "cli"
    gw.handlers.remove("config.set")
    val r = repo(gw)
    r.open("s1")
    runCurrent()
    assertEquals("s1", r.transcript.value?.sessionId)
    assertEquals(null, r.error.value)
  }

  @Test
  fun resumesExistingAndAppliesEvents() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { snapshot(5) }
    val r = repo(gw)
    r.open("s1")
    runCurrent()
    gw.events.emit(event("message.delta", """{"text":"Hi","turn_id":"t"}""", 6))
    assertEquals("Hi", (r.transcript.value!!.items.last() as TranscriptItem.Assistant).text)
  }

  @Test
  fun eventsDuringSubscribeAreNotLost() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    val answer = CompletableDeferred<JsonElement>()
    gw.handlers["session.resume"] = { answer.await() }
    val r = repo(gw)
    r.open("s1")
    runCurrent()
    // The subscription is live before the snapshot reply is processed.
    gw.events.emit(event("message.delta", """{"text":"early","turn_id":"t"}""", 6))
    answer.complete(snapshot(5))
    runCurrent()
    assertEquals("early", (r.transcript.value!!.items.last() as TranscriptItem.Assistant).text)
  }

  @Test
  fun reconnectCatchesUpInOrder() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { snapshot(5) }
    val r = repo(gw)
    r.open("s1")
    runCurrent()
    gw.events.emit(event("message.delta", """{"text":"A","turn_id":"t"}""", 6))

    // Reconnect: a live event (seq 9) arrives before the replay of 7 and 8 is applied.
    val since = CompletableDeferred<JsonElement>()
    gw.handlers["session.resume"] = { snapshot(8) }
    gw.handlers["session.events.since"] = { since.await() }
    gw.reconnect()
    runCurrent()
    gw.events.emit(event("message.delta", """{"text":"D","turn_id":"t"}""", 9))
    since.complete(
      json(
        """{"events":[
        {"type":"message.delta","session_id":"s1","payload":{"text":"B","turn_id":"t"},"replay_epoch":"e1","seq":7},
        {"type":"message.delta","session_id":"s1","payload":{"text":"C","turn_id":"t"},"replay_epoch":"e1","seq":8}],
        "snapshot_required":false,"truncated":false}""",
      ),
    )
    runCurrent()
    val sinceCall = gw.calls.last { it.first == "session.events.since" }.second
    assertEquals("6", sinceCall["last_sequence"].toString())
    assertEquals("ABCD", (r.transcript.value!!.items.last() as TranscriptItem.Assistant).text)
  }

  @Test
  fun reconnectEndsATurnHermesNoLongerRuns() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { snapshot(5) }
    val r = repo(gw)
    r.open("s1")
    runCurrent()
    gw.events.emit(event("message.start", """{"turn_id":"t"}""", 6))
    assertTrue(r.transcript.value!!.running)

    // Hermes restarted mid-turn: nothing to replay, and the thread is idle.
    gw.handlers["session.events.since"] = { json("""{"events":[],"snapshot_required":false,"truncated":false}""") }
    gw.reconnect()
    runCurrent()
    assertFalse(r.transcript.value!!.running)
  }

  @Test
  fun reconnectKeepsATurnThatStartedSinceTheSnapshot() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { snapshot(5) }
    val r = repo(gw)
    r.open("s1")
    runCurrent()
    gw.handlers["session.events.since"] = {
      json(
        """{"events":[{"type":"message.start","session_id":"s1","payload":{"turn_id":"t2"},"replay_epoch":"e1","seq":6}],
        "snapshot_required":false,"truncated":false}""",
      )
    }
    gw.reconnect()
    runCurrent()
    assertTrue(r.transcript.value!!.running)
  }

  @Test
  fun reconnectWithSnapshotRequiredAdoptsSnapshot() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { snapshot(5) }
    val r = repo(gw)
    r.open("s1")
    runCurrent()
    gw.handlers["session.resume"] = {
      snapshot(40, "e2", """[{"role":"user","content":"q","row_id":1},{"role":"assistant","content":"done","row_id":2}]""")
    }
    gw.handlers["session.events.since"] = { json("""{"events":[],"snapshot_required":true,"truncated":true}""") }
    gw.reconnect()
    runCurrent()
    val t = r.transcript.value!!
    assertEquals(40, t.lastSequence)
    assertEquals("e2", t.replayEpoch)
    assertEquals("done", (t.items.last() as TranscriptItem.Assistant).text)
  }

  @Test
  fun submitShowsMessageAndSendsSubmissionId() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { snapshot(0) }
    gw.handlers["prompt.submit"] = { json("""{"status":"queued"}""") }
    val r = repo(gw)
    r.open("s1")
    runCurrent()
    r.submit("hello")
    runCurrent()
    val p = gw.calls.last().second
    assertEquals("hello", p.string("text"))
    assertTrue(p.string("submission_id")!!.startsWith("app-"))
    val item = r.transcript.value!!.items.last() as TranscriptItem.User
    assertTrue(item.pending)
    assertTrue(r.transcript.value!!.running)
  }

  @Test
  fun failedSubmitShowsError() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { snapshot(0) }
    gw.handlers["prompt.submit"] = {
      throw RpcException(4001, "session_busy", json("""{"reason":"session_busy"}""").jsonObject)
    }
    val r = repo(gw)
    r.open("s1")
    runCurrent()
    r.submit("hello")
    runCurrent()
    val notice = r.transcript.value!!.items.last() as TranscriptItem.Notice
    assertTrue(notice.text, notice.text.contains("still working"))
    assertFalse(r.transcript.value!!.running)
  }

  @Test
  fun interruptAndClarifyUseCurrentGeneration() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { snapshot(0) }
    gw.handlers["session.interrupt"] = { json("{}") }
    gw.handlers["clarify.respond"] = { json("""{"status":"resolved"}""") }
    val r = repo(gw)
    r.open("s1")
    runCurrent()
    gw.events.emit(GatewayEvent("message.start", "s1", json("""{"turn_id":"t"}""").jsonObject, 1, "e1", 9))
    r.interrupt()
    r.answerQuestion("q1", 9, "main")
    runCurrent()
    val interrupt = gw.calls.first { it.first == "session.interrupt" }.second
    assertEquals("9", interrupt["execution_generation"].toString())
    val clarify = gw.calls.first { it.first == "clarify.respond" }.second
    assertEquals("main", clarify.string("answer"))
    assertEquals("q1", clarify.string("prompt_id"))
  }

  @Test
  fun resumeErrorIsReported() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = {
      throw RpcException(4001, "permission_denied", json("""{"reason":"permission_denied"}""").jsonObject)
    }
    val r = repo(gw)
    r.open("s1")
    runCurrent()
    assertEquals("Hermes refused that request.", r.error.value)
  }

  @Test
  fun missingThreadStartsNewOne() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { throw RpcException(4001, "not_found", json("""{"reason":"not_found"}""").jsonObject) }
    gw.handlers["session.create"] = { snapshot(0) }
    val r = repo(gw)
    r.open("gone")
    runCurrent()
    assertEquals(listOf("session.resume", "session.create"), gw.calls.map { it.first }.filter { it != "subagent.list" && it != "process.list" && it != "session.control.read" })
    assertEquals("s1", r.transcript.value?.sessionId)
    assertEquals(null, r.error.value)
  }

  @Test
  fun serverRequestsWithNoUiAreDeclinedButSudoAndSecretNever() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    repo(gw)
    runCurrent()
    gw.serverRequests.emit(ServerRequest("srq-0", "vault.unlock", json("{}").jsonObject))
    // A decline from the only viewer would end these at once: they get a card instead.
    gw.serverRequests.emit(ServerRequest("srq-1", "sudo", json("{}").jsonObject))
    gw.serverRequests.emit(ServerRequest("srq-2", "secret", json("{}").jsonObject))
    assertEquals(listOf("srq-0"), gw.declined)
  }

  @Test
  fun waitsForConnectionBeforeOpening() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.state.value = ConnectionState.Connecting(1)
    gw.handlers["session.resume"] = { snapshot(0) }
    val r = repo(gw)
    r.open("s1")
    runCurrent()
    assertTrue(gw.calls.isEmpty())
    gw.state.value = ConnectionState.Connected
    gw.reconnect()
    runCurrent()
    assertEquals("s1", r.transcript.value?.sessionId)
  }

  private fun runningSnapshot() = json(
    """{"session_id":"s1","messages":[],"running":true,"execution_generation":4,"last_sequence":1,"replay_epoch":"e1"}""",
  )

  @Test
  fun steeringAddsToTheRunningTurn() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { runningSnapshot() }
    gw.handlers["session.steer"] = { json("""{"status":"queued","text":"use tabs","execution_generation":4}""") }
    val r = repo(gw)
    r.open("s1")
    runCurrent()
    r.steer("use tabs")
    runCurrent()
    val (method, params) = gw.calls.last()
    assertEquals("session.steer", method)
    assertEquals("use tabs", params.string("text"))
    assertEquals("4", params["execution_generation"].toString())
    val row = r.transcript.value!!.items.single() as TranscriptItem.User
    assertTrue(row.steer)
    assertFalse(row.pending)
  }

  @Test
  fun aSteerNoAgentCouldTakeGoesAsTheNextMessage() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { runningSnapshot() }
    gw.handlers["session.steer"] = { json("""{"status":"rejected","text":"x","delivered":false}""") }
    gw.handlers["prompt.submit"] = { json("""{"status":"queued"}""") }
    val r = repo(gw)
    r.open("s1")
    runCurrent()
    r.steer("use tabs")
    runCurrent()
    assertEquals(listOf("session.resume", "session.steer", "prompt.submit"), gw.calls.map { it.first }.filter { it != "config.set" && it != "subagent.list" && it != "process.list" && it != "session.control.read" })
    val row = r.transcript.value!!.items.single() as TranscriptItem.User
    assertFalse(row.steer)
    assertEquals("use tabs", row.text)

    // Rejected after delivery: never sent twice, the user is told.
    gw.handlers["session.steer"] = { json("""{"status":"rejected","text":"x"}""") }
    r.steer("again")
    runCurrent()
    assertEquals("prompt.submit", gw.calls.filter { it.first == "prompt.submit" }.single().first)
    assertTrue(r.error.value!!.contains("didn't take"))
  }

  @Test
  fun commandsPrintOrSendWhatHermesExpands() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { snapshot(0) }
    gw.handlers["prompt.submit"] = { json("""{"status":"queued"}""") }
    gw.handlers["slash.exec"] = { p ->
      when (p.string("command")) {
        "/status" -> json("""{"type":"exec","output":"Model: fake"}""")
        "/release-notes 1.4" -> json("""{"type":"skill","name":"release-notes","message":"[IMPORTANT: skill body]","display":"/release-notes 1.4"}""")
        "/plan x" -> json("""{"type":"send","message":"Plan: x","display":"/plan x","notice":"Planning first"}""")
        "/draft" -> json("""{"type":"prefill","message":"Dear team,"}""")
        else -> throw RpcException(4003, "command_not_allowed", json("""{"reason":"command_not_allowed"}""").jsonObject)
      }
    }
    val r = repo(gw)
    r.open("s1")
    runCurrent()

    assertEquals(CommandOutcome.Output("Model: fake"), r.runCommand("/status"))
    assertEquals(TranscriptItem.CommandResult::class, r.transcript.value!!.items.last()::class)

    assertEquals(CommandOutcome.Sent("/release-notes 1.4", null), r.runCommand("/release-notes 1.4"))
    runCurrent()
    // The expanded body goes to Hermes; the thread shows what was typed.
    assertEquals("[IMPORTANT: skill body]", gw.calls.last { it.first == "prompt.submit" }.second.string("text"))
    assertEquals("/release-notes 1.4", (r.transcript.value!!.items.last() as TranscriptItem.User).text)

    r.runCommand("/plan x")
    val items = r.transcript.value!!.items
    assertEquals("Planning first", (items[items.size - 2] as TranscriptItem.Notice).text)

    assertEquals(CommandOutcome.Prefill("Dear team,"), r.runCommand("/draft"))
    val refused = r.runCommand("/yolo")
    assertTrue(refused is CommandOutcome.Failed)
    assertTrue((r.transcript.value!!.items.last() as TranscriptItem.CommandResult).isError)
  }

  private val threeTurns = """[
    {"row_id":1,"role":"user","content":"one"},{"row_id":2,"role":"assistant","content":"First"},
    {"row_id":3,"role":"user","content":"two"},{"row_id":4,"role":"assistant","content":"Second"},
    {"row_id":5,"role":"user","content":"three"},{"row_id":6,"role":"assistant","content":"Third"}]"""

  @Test
  fun editCutsBeforeTheMessageAndAsksForConsent() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { snapshot(5, messages = threeTurns) }
    gw.handlers["prompt.submit"] = { json("""{"status":"queued"}""") }
    val r = repo(gw)
    r.open("s1")
    runCurrent()

    assertEquals(null, r.rewind(3, "two, better"))
    val submit = gw.calls.last { it.first == "prompt.submit" }.second
    assertEquals("two, better", submit.string("text"))
    assertEquals(3L, submit.long("truncate_before_row_id"))
    assertEquals(true, submit.bool("confirm_truncate"))
    // Two of the user's messages go (two and three): the deep-cut consent too; not empty.
    assertEquals(true, submit.bool("confirm_deep_truncate"))
    assertEquals(null, submit["confirm_empty_truncate"])
    val texts = r.transcript.value!!.items.map {
      when (it) {
        is TranscriptItem.User -> it.text
        is TranscriptItem.Assistant -> it.text
        else -> "?"
      }
    }
    assertEquals(listOf("one", "First", "two, better"), texts)
  }

  @Test
  fun editingTheFirstMessageSaysTheThreadEmpties() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { snapshot(5, messages = threeTurns) }
    gw.handlers["prompt.submit"] = { json("""{"status":"queued"}""") }
    val r = repo(gw)
    r.open("s1")
    runCurrent()
    r.rewind(1, "uno")
    assertEquals(true, gw.calls.last { it.first == "prompt.submit" }.second.bool("confirm_empty_truncate"))
  }

  @Test
  fun aRefusedEditReloadsTheThread() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { snapshot(5, messages = threeTurns) }
    gw.handlers["prompt.submit"] = { throw RpcException(4018, "stale", null) }
    val r = repo(gw)
    r.open("s1")
    runCurrent()
    assertEquals("That message changed on another device. Try again.", r.rewind(3, "two, better"))
    assertEquals(6, r.transcript.value!!.items.size)
    assertEquals(2, gw.calls.count { it.first == "session.resume" })
  }

  @Test
  fun branchOpensWhereHermesPutIt() = runTest(UnconfinedTestDispatcher()) {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { snapshot(5, messages = threeTurns) }
    gw.handlers["session.mutate"] = { json("""{"session_id":"s1","revision":2,"operation":"branch","applied":true,"branched_session_id":"s9"}""") }
    val r = repo(gw)
    r.open("s1")
    runCurrent()
    assertEquals("s9", r.branch(4).getOrThrow())
    val mutate = gw.calls.last { it.first == "session.mutate" }.second
    assertEquals("branch", mutate.string("operation"))
    assertEquals(4L, (mutate["payload"] as JsonObject).long("through_message_id"))
  }
}

