package io.github.rashkash103.hermes.push

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.RequestDetail
import java.io.IOException
import kotlinx.coroutines.test.runTest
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
      RequestDetail(id, "approval", "s1", "Deploy", buildJsonObject { put("command", "kubectl rollout restart deploy/web") })
    }, board)
    handler.handle(PushPayload(PushPayload.Kind.Approval, "prompt:p1", "p1", "s1"))
    val n = board.prompts.single()
    assertEquals("prompt:p1", n.tag)
    assertEquals("s1", n.sessionId)
    assertEquals("Approve a command? · Deploy", n.title)
    assertEquals("kubectl rollout restart deploy/web", n.text)
    assertTrue(n.isCommand)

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

    val unpaired = Board()
    PushHandler({ null }, { _, _ -> error("no call") }, unpaired).handle(PushPayload(PushPayload.Kind.Approval, "prompt:a", "a", "s1"))
    assertTrue(unpaired.prompts.isEmpty())
  }

  @Test
  fun questionsAndDesktopOnlyPrompts() {
    val q = PushHandler.notice("t", RequestDetail("q", "clarify", "s", null, buildJsonObject { put("question", "Which branch?") }))
    assertEquals("Hermes has a question", q.title)
    assertEquals("Which branch?", q.text)
    val sudo = PushHandler.notice("t", RequestDetail("srq", "sudo", "s", null, buildJsonObject { put("command", "apt upgrade") }))
    assertEquals("Answer it on the desktop for now.", sudo.text)
  }
}
