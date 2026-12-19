package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.InboxList
import io.github.rashkash103.hermes.core.bridge.PendingRequest
import io.github.rashkash103.hermes.core.bridge.RequestDetail
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxTest {
  private val creds = BridgeCredentials("https://bridge.example", "dev_1")

  private class FakeRemote : InboxRemote {
    var list = InboxList()
    var fail = false
    val details = mutableMapOf<String, RequestDetail>()
    val fetched = mutableListOf<String>()
    override suspend fun inbox(creds: BridgeCredentials): InboxList {
      if (fail) throw IOException("offline")
      return list
    }
    override suspend fun request(creds: BridgeCredentials, id: String): RequestDetail? {
      fetched += id
      return details[id]
    }
  }

  private fun pending(id: String, kind: String) = PendingRequest(id, kind, "s-$id", 3, "2026-12-18T10:00:00Z")

  private fun detail(id: String, kind: String, payload: JsonObject) = RequestDetail(id, kind, "s-$id", title = "Deploy", payload = payload)

  @Test
  fun listsOpenPromptsWithTheirTextFetchedOnce() = runTest {
    val remote = FakeRemote()
    remote.list = InboxList(listOf(pending("a", "approval"), pending("q", "clarify"), pending("srq-1", "sudo")))
    remote.details["a"] = detail("a", "approval", buildJsonObject { put("command", "rm -rf build") })
    remote.details["q"] = detail("q", "clarify", buildJsonObject { put("question", "Which branch?") })
    remote.details["srq-1"] = detail("srq-1", "sudo", buildJsonObject { put("command", "apt upgrade") })
    val inbox = Inbox(remote, { creds }, gateway = null, scope = this)

    inbox.refresh()
    val items = inbox.state.value.items
    assertEquals(listOf("a", "q", "srq-1"), items.map { it.id })
    assertEquals("rm -rf build", items[0].text)
    assertEquals("Which branch?", items[1].text)
    // A sudo request shows its command; the phone answers it in the thread.
    assertEquals("apt upgrade", items[2].text)
    assertTrue(items[2].answerable)
    assertEquals("Deploy", items[0].threadTitle)
    assertEquals(Instant.parse("2026-12-18T10:00:00Z"), items[0].openedAt)

    inbox.refresh()
    assertEquals(listOf("a", "q", "srq-1"), remote.fetched)

    // Answered elsewhere: gone from the list, and forgotten.
    remote.list = InboxList(listOf(pending("q", "clarify")))
    inbox.refresh()
    assertEquals(listOf("q"), inbox.state.value.items.map { it.id })
  }

  @Test
  fun keepsTheLastListWhenOfflineAndSaysWhenItMayBeShort() = runTest {
    val remote = FakeRemote()
    remote.list = InboxList(listOf(pending("a", "approval")), state = "no_plugin")
    val inbox = Inbox(remote, { creds }, gateway = null, scope = this)
    inbox.refresh()
    assertFalse(inbox.state.value.complete)
    remote.fail = true
    inbox.refresh()
    assertEquals(1, inbox.state.value.items.size)
    inbox.dismiss("a")
    assertEquals(0, inbox.state.value.items.size)
  }

  @Test
  fun aBatchQuestionShowsItsFirstQuestion() {
    val p = buildJsonObject {
      put("questions", buildJsonArray { add(buildJsonObject { put("qid", "q1"); put("question", "Ship it?") }) })
    }
    assertEquals("Ship it?", Inbox.item(pending("srq-2", "clarify"), detail("srq-2", "clarify", p)).text)
  }
}
