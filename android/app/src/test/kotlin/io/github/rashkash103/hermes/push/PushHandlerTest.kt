package io.github.rashkash103.hermes.push

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.BridgeException
import io.github.rashkash103.hermes.core.bridge.RequestDetail
import io.github.rashkash103.hermes.core.bridge.ThreadSummary
import java.io.IOException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PushHandlerTest {
  private val creds = BridgeCredentials("https://bridge.example", "dev_1")

  private class Board : NoticeBoard {
    val prompts = mutableListOf<PromptNotice>()
    val runs = mutableListOf<RunNotice>()
    val cleared = mutableListOf<String>()
    override fun prompt(n: PromptNotice) { prompts += n }
    override fun runEnded(n: RunNotice) { runs += n }
    override fun clear(tag: String) { cleared += tag }
    val progress = mutableListOf<io.github.rashkash103.hermes.data.Tracker>()
    val progressCleared = mutableListOf<String>()
    override fun progress(t: io.github.rashkash103.hermes.data.Tracker) { progress += t }
    override fun clearProgress(ref: String) { progressCleared += ref }
  }

  private val ref = "0123456789abcdef"

  private fun tracker(status: String, hidden: Boolean = false) = io.github.rashkash103.hermes.data.Tracker.parse(
    io.github.rashkash103.hermes.core.rpc.GatewayJson.parseToJsonElement(
      """{"ref":"$ref","session_id":"s1","title":"Ship it","status":"$status","steps":[],"percent":50,"hidden":$hidden,"version":1}""",
    ) as kotlinx.serialization.json.JsonObject,
  )

  @Test
  fun aProgressPushShowsOnlyAPinnedTracker() = runTest {
    val board = Board()
    var pinned = setOf(ref)
    var current = tracker("running")
    val handler = PushHandler({ creds }, { _, _ -> null }, board, pinnedTrackers = { pinned }, tracker = { _, r -> current.takeIf { r == ref } })
    val push = PushPayload.fromJson("""{"v":1,"kind":"progress","id":"progress:$ref","ref":"$ref","session_id":"s1"}""".toByteArray())!!
    assertEquals(ref, push.ref)
    handler.handle(push)
    assertEquals("Ship it", board.progress.single().title)
    // Hidden by Hermes, or unpinned on another phone: off the lock screen.
    current = tracker("running", hidden = true)
    handler.handle(push)
    pinned = emptySet()
    current = tracker("running")
    handler.handle(push)
    assertEquals(listOf(ref, ref), board.progressCleared)
    assertEquals(1, board.progress.size)
    // A ref that isn't one isn't a push.
    assertNull(PushPayload.fromJson("""{"v":1,"kind":"progress","id":"p","ref":"Ship it"}""".toByteArray()))
  }

  @Test
  fun theMainThreadIsCalledMainNotItsHermesTitle() = runTest {
    val board = Board()
    val handler = PushHandler(
      { creds }, { _, _ -> null }, board,
      summary = { _, id -> ThreadSummary(id, title = "Set up the calendar", preview = "Done.") },
      mainSessionId = { "main" },
    )
    handler.handle(PushPayload(PushPayload.Kind.Done, "turn:t1", null, "main"))
    handler.handle(PushPayload(PushPayload.Kind.Done, "turn:t2", null, "s2"))
    assertEquals(listOf("Main", "Set up the calendar"), board.runs.map { it.thread })
  }

  @Test
  fun aRunThatEndsInTheThreadOnScreenSaysNothing() = runTest {
    val board = Board()
    val handler = PushHandler({ creds }, { _, _ -> null }, board, onScreen = { it == "s1" })
    handler.handle(PushPayload(PushPayload.Kind.Done, "turn:t1", null, "s1"))
    handler.handle(PushPayload(PushPayload.Kind.Done, "turn:t2", null, "s2"))
    assertEquals(listOf("s2"), board.runs.map { it.sessionId })
  }

  @Test
  fun payloadsParseFromBothTransports() {
    val json = """{"v":1,"kind":"approval","id":"prompt:p1","request_id":"p1","session_id":"s1"}"""
    assertEquals(PushPayload(PushPayload.Kind.Approval, "prompt:p1", "p1", "s1"), PushPayload.fromJson(json.toByteArray()))
    assertEquals(
      PushPayload(PushPayload.Kind.Done, "turn:t1", null, "s1"),
      PushPayload.fromMap(mapOf("v" to "1", "kind" to "done", "id" to "turn:t1", "session_id" to "s1")),
    )
    // Unknown version or kind, or a field the kind needs missing: ignored.
    assertNull(PushPayload.fromJson("""{"v":2,"kind":"approval","id":"x","request_id":"p"}""".toByteArray()))
    assertNull(PushPayload.fromMap(mapOf("v" to "1", "kind" to "pigeon", "id" to "x")))
    assertNull(PushPayload.fromMap(mapOf("v" to "1", "kind" to "approval", "id" to "x")))
    assertNull(PushPayload.fromMap(mapOf("v" to "1", "kind" to "done", "id" to "x")))
    assertNull(PushPayload.fromJson("not json".toByteArray()))
    assertNull(PushPayload.fromJson("""{"v":1,"kind":"resolved","id":"${"x".repeat(200)}","request_id":"p"}""".toByteArray()))
  }

  @Test
  fun aPromptShowsWhatTheBridgeSaysNotWhatThePushSays() = runTest {
    val board = Board()
    val handler = PushHandler({ creds }, { _, id ->
      RequestDetail(
        id, "approval", "s1", 7, "Deploy",
        buildJsonObject {
          put("command", "kubectl rollout restart deploy/web")
          put("choices", JsonArray(listOf("once", "session", "deny").map(::JsonPrimitive)))
          put("timeout_s", 300)
        },
      )
    }, board)
    handler.handle(PushPayload(PushPayload.Kind.Approval, "prompt:p1", "p1", "s1"))
    val n = board.prompts.single()
    assertEquals("prompt:p1", n.tag)
    assertEquals("s1", n.sessionId)
    assertEquals("Approve a command?", n.title)
    assertEquals("Deploy", n.thread)
    assertEquals("kubectl rollout restart deploy/web", n.text)
    assertTrue(n.isCommand)
    // What answering from the notification needs.
    assertEquals("p1", n.promptId)
    assertEquals(7L, n.generation)
    assertEquals(listOf("once", "session", "deny"), n.choices)
    assertEquals(300L, n.timeoutSeconds)

    handler.handle(PushPayload(PushPayload.Kind.Resolved, "prompt:p1", "p1"))
    assertEquals(listOf("prompt:p1"), board.cleared)
  }

  @Test
  fun aPromptAlreadyGoneIsClearedAndOfflineStillSaysSomethingWaits() = runTest {
    val board = Board()
    PushHandler({ creds }, { _, _ -> null }, board).handle(PushPayload(PushPayload.Kind.Question, "prompt:q", "q", "s1"))
    assertEquals(listOf("prompt:q"), board.cleared)

    PushHandler({ creds }, { _, _ -> throw IOException("offline") }, board).handle(PushPayload(PushPayload.Kind.Approval, "prompt:a", "a", "s1"))
    assertEquals("Approve a command?", board.prompts.single().title)
  }

  @Test
  fun finishedRunsAndUnpairedPhones() = runTest {
    val board = Board()
    val handler = PushHandler({ creds }, { _, _ -> null }, board)
    handler.handle(PushPayload(PushPayload.Kind.Done, "turn:t1", null, "s1"))
    handler.handle(PushPayload(PushPayload.Kind.Error, "turn:t2", null, "s2"))
    assertEquals(listOf("Hermes finished", "Hermes ran into an error"), board.runs.map { it.title })

    // With the bridge's summary: the reply's start, and the thread's live notification goes.
    val withSummary = Board()
    var refreshed = 0
    PushHandler({ creds }, { _, _ -> null }, withSummary, summary = { _, id -> ThreadSummary(id, "Garden", "Plant them in May.") }, afterPush = { refreshed++ })
      .handle(PushPayload(PushPayload.Kind.Done, "turn:t3", null, "s3"))
    assertEquals(1, refreshed)
    val n = withSummary.runs.single()
    assertEquals("Plant them in May.", n.preview)
    assertEquals("Garden", n.thread)
    assertEquals(listOf("run:s3"), withSummary.cleared)
    // The summary failing still leaves a notification.
    val offline = Board()
    PushHandler({ creds }, { _, _ -> null }, offline, summary = { _, _ -> throw IOException("offline") })
      .handle(PushPayload(PushPayload.Kind.Done, "turn:t4", null, "s4"))
    assertEquals("Tap to see the reply.", offline.runs.single().text)

    // A reply that is Hermes' "nothing to say" marker announces nothing.
    val silent = Board()
    PushHandler({ creds }, { _, _ -> null }, silent, summary = { _, id -> ThreadSummary(id, "Morning brief", "[SILENT]") })
      .handle(PushPayload(PushPayload.Kind.Done, "turn:t5", null, "s5"))
    assertTrue(silent.runs.isEmpty())

    val unpaired = Board()
    PushHandler({ null }, { _, _ -> error("no call") }, unpaired).handle(PushPayload(PushPayload.Kind.Approval, "prompt:a", "a", "s1"))
    assertTrue(unpaired.prompts.isEmpty())
  }

  @Test
  fun questionsAndDesktopOnlyPrompts() {
    val q = PushHandler.notice(
      "t",
      RequestDetail("q", "clarify", "s", 3, null, buildJsonObject {
        put("question", "Which branch?")
        put("choices", JsonArray(listOf("main", "dev").map(::JsonPrimitive)))
      }),
    )
    assertEquals("Hermes has a question", q.title)
    assertEquals("Which branch?", q.text)
    assertEquals(PromptNotice.Kind.Question, q.kind)
    assertEquals(listOf("main", "dev"), q.choices)

    // Several answers at once, or a batch of questions: answered in the app.
    val multi = PushHandler.notice("t", RequestDetail("q", "clarify", "s", 3, null, buildJsonObject {
      put("question", "Which?")
      put("multi_select", true)
      put("choices", JsonArray(listOf(JsonPrimitive("a"))))
    }))
    assertEquals(PromptNotice.Kind.Other, multi.kind)
    assertTrue(multi.choices.isEmpty())

    val sudo = PushHandler.notice("t", RequestDetail("srq", "sudo", "s", 0, null, buildJsonObject { put("command", "apt upgrade") }))
    assertEquals("sudo apt upgrade", sudo.text)
    assertEquals(PromptNotice.Kind.Other, sudo.kind)
  }

  @Test
  fun questionAnswersFromTheNotification() = runTest {
    val sent = mutableListOf<List<Any>>()
    val answers = QuestionAnswers({ creds }) { _, prompt, session, gen, text -> sent += listOf(prompt, session, gen, text) }
    assertEquals(QuestionAnswers.Outcome.Sent, answers.answer("s", "q", 3, "  dev  "))
    assertEquals(listOf<Any>("q", "s", 3L, "dev"), sent.single())
    assertEquals(QuestionAnswers.Outcome.Failed, answers.answer("s", "q", 3, "   "))

    val settled = QuestionAnswers({ creds }) { _, _, _, _, _ -> throw BridgeException(409, "already_resolved", "gone") }
    assertEquals(QuestionAnswers.Outcome.AlreadySettled, settled.answer("s", "q", 3, "dev"))
    val offline = QuestionAnswers({ creds }) { _, _, _, _, _ -> throw IOException("offline") }
    assertEquals(QuestionAnswers.Outcome.Failed, offline.answer("s", "q", 3, "dev"))
  }

  @Test
  fun repliesAndStopFromARunsNotification() = runTest {
    val sent = mutableListOf<String>()
    val ok = ThreadActions({ creds }, { _, s, t -> sent += "$s:$t" }, { _, s -> sent += "stop:$s" })
    assertEquals(ThreadActions.Outcome.Done, ok.reply("s1", " more please "))
    assertEquals(ThreadActions.Outcome.Done, ok.stop("s1"))
    assertEquals(listOf("s1:more please", "stop:s1"), sent)
    assertTrue(ok.reply("s1", "  ") is ThreadActions.Outcome.Failed)

    val refused = ThreadActions({ creds }, { _, _, _ -> throw BridgeException(409, "commands_not_allowed", "no") }, { _, _ -> })
    assertEquals(ThreadActions.Outcome.Failed("Commands can't be sent from here"), refused.reply("s1", "/yolo"))
    val unpaired = ThreadActions({ null }, { _, _, _ -> error("no call") }, { _, _ -> error("no call") })
    assertTrue(unpaired.stop("s1") is ThreadActions.Outcome.Failed)
  }

  @Test
  fun aPushTargetSaysWhetherPushesWillArrive() = runTest {
    val ready = mutableListOf<Boolean>()
    val targets = PushTargets({ creds }, { _, _ -> }, { ready += it }, warn = {})
    targets.unifiedPush("https://ntfy.example/up1", "key", "auth")
    targets.none()
    PushTargets({ creds }, { _, _ -> throw IOException("offline") }, { ready += it }, warn = {}).fcm("token")
    assertEquals(listOf(true, false), ready)
  }
}
