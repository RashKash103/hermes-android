package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.bridge.StateWrite
import io.github.rashkash103.hermes.core.bridge.UserState
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.ui.artifacts.Artifact
import io.github.rashkash103.hermes.ui.artifacts.ArtifactKind
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PinsTest {
  private class Bridge(var revision: Long = 0, var state: JsonObject = JsonObject(emptyMap())) : StateRemote {
    var before: (() -> Unit)? = null

    override suspend fun get() = UserState(revision, state)

    override suspend fun put(revision: Long, state: JsonObject): StateWrite {
      val first = before
      before = null
      first?.invoke()
      if (revision != this.revision) return StateWrite.Conflict(UserState(this.revision, this.state))
      this.revision++
      this.state = state
      return StateWrite.Saved(this.revision)
    }
  }

  private class MemoryCache : PinCache {
    val files = HashMap<String, String>()

    override suspend fun clear() = files.clear()

    override suspend fun read(name: String) = files[name]

    override suspend fun write(name: String, text: String) {
      files[name] = text
    }

    override suspend fun delete(name: String) {
      files.remove(name)
    }
  }

  private val pulse = Artifact(ArtifactKind.Markdown, "# Pulse v1", "Pulse", 1, "pulse")

  private fun showCall(id: String, content: String) = buildJsonObject {
    put("role", "tool")
    put("name", "show_artifact")
    put("tool_call_id", "c-$content")
    put(
      "args",
      buildJsonObject {
        put("title", "Pulse")
        put("kind", "markdown")
        put("id", id)
        put("content", content)
      },
    )
  }

  @Test
  fun pinsKeepNoMessageTextOnTheBridgeAndOtherKeys() = runBlocking {
    val bridge = Bridge(state = GatewayJson.parseToJsonElement("""{"settings": {"auto_file": true}}""") as JsonObject)
    val pins = PinRepository({ bridge }, ThreadRepositoryTest.FakeGateway(), MemoryCache())
    assertNull(pins.pin("t1", pulse, now = 5))
    val stored = bridge.state["pins"].toString()
    assertFalse("Pulse" in stored || "pulse" in stored)
    assertTrue(bridge.state.containsKey("settings"))
    assertTrue(pins.isPinned("t1", pulse))
    assertEquals(pulse, pins.pins.value.single().artifact)
    // Pinning it again changes nothing.
    assertNull(pins.pin("t1", pulse))
    assertEquals(1, pins.pins.value.size)
  }

  @Test
  fun aConflictIsMergedNotLost() = runBlocking {
    val bridge = Bridge()
    val other = PinRepository({ bridge }, ThreadRepositoryTest.FakeGateway(), MemoryCache())
    val mine = PinRepository({ bridge }, ThreadRepositoryTest.FakeGateway(), MemoryCache())
    mine.load()
    bridge.before = { runBlocking { other.pin("t2", pulse.copy(id = "other")) } }
    assertNull(mine.pin("t1", pulse))
    assertEquals(2, PinRepository.pinsOf(bridge.state).size)
    val key = mine.pins.value.first { it.pin.thread == "t1" }.pin.key
    assertNull(mine.unpin(key))
    assertEquals(listOf("t2"), PinRepository.pinsOf(bridge.state).map { it.thread })
  }

  @Test
  fun anotherPhoneReadsThePinFromTheThreadAtItsNewestVersion() = runBlocking {
    val bridge = Bridge()
    PinRepository({ bridge }, ThreadRepositoryTest.FakeGateway(), MemoryCache()).pin("t1", pulse)
    val gw = ThreadRepositoryTest.FakeGateway()
    val pages = ArrayDeque(
      listOf(
        // Newest first: the second call, then an older page with the first.
        buildJsonObject {
          put("rows", JsonArray(listOf(showCall("pulse", "# Pulse v2"))))
          put("next_cursor", "c1")
        },
        buildJsonObject {
          put("rows", JsonArray(listOf(showCall("pulse", "# Pulse v1"), showCall("garden", "# Garden"))))
          put("next_cursor", JsonPrimitive(null as String?))
        },
      ),
    )
    gw.handlers["session.transcript"] = { pages.removeFirst() }
    val phone = PinRepository({ bridge }, gw, MemoryCache())
    assertTrue(phone.load())
    val got = phone.pins.value.single().artifact!!
    assertEquals("# Pulse v2", got.source)
    assertEquals(2, got.version)
    // No plugin store here (the method is unknown): it read the thread, newest first.
    assertEquals("plugin.hermes-android.artifact", gw.calls.first().first)
    assertEquals("latest", (gw.calls.first { it.first == "session.transcript" }.second["order"] as JsonPrimitive).content)
    phone.forget()
    assertTrue(phone.pins.value.isEmpty())
  }

  @Test
  fun aPinnedLiveDashboardIsRedrawnByItsScript() = runBlocking {
    val bridge = Bridge()
    PinRepository({ bridge }, ThreadRepositoryTest.FakeGateway(), MemoryCache()).pin("t1", pulse)
    val gw = ThreadRepositoryTest.FakeGateway()
    fun record(content: String) =
      """{"id": "pulse", "title": "Pulse", "kind": "dashboard", "content": "$content", "version": 7, "refresh": {"every": 60}}"""
    gw.handlers["plugin.hermes-android.artifact"] = { GatewayJson.parseToJsonElement(record("kept")) }
    gw.handlers["plugin.hermes-android.refresh_artifact"] = { GatewayJson.parseToJsonElement("""{"artifact": ${record("live")}}""") }
    val phone = PinRepository({ bridge }, gw, MemoryCache())
    phone.load()
    assertEquals("live", phone.pins.value.single().artifact!!.source)
    // Not forced: the plugin leaves a fresh copy be, however often the list loads.
    assertFalse("force" in gw.calls.last().second)
  }

  @Test
  fun thePluginsCopyWinsOverTheThread() = runBlocking {
    val bridge = Bridge()
    PinRepository({ bridge }, ThreadRepositoryTest.FakeGateway(), MemoryCache()).pin("t1", pulse)
    val gw = ThreadRepositoryTest.FakeGateway()
    gw.handlers["plugin.hermes-android.artifact"] = { p ->
      assertEquals(PinRepository.refOf("tool:pulse"), (p["ref"] as JsonPrimitive).content)
      GatewayJson.parseToJsonElement("""{"id": "pulse", "title": "Pulse", "kind": "markdown", "content": "# From a cron job", "version": 7}""")
    }
    val phone = PinRepository({ bridge }, gw, MemoryCache())
    phone.load()
    val got = phone.pins.value.single().artifact!!
    assertEquals("# From a cron job", got.source)
    assertEquals(7, got.version)
    assertTrue(gw.calls.none { it.first == "session.transcript" })
    assertNull(LiveArtifacts.parse(GatewayJson.parseToJsonElement("""{"error": "not_found"}""") as JsonObject))
  }

  @Test
  fun aToolArtifactIsPinnedOnceWhicheverThreadPinsIt() = runBlocking {
    val bridge = Bridge()
    val pins = PinRepository({ bridge }, ThreadRepositoryTest.FakeGateway(), MemoryCache())
    pins.pin("t1", pulse)
    assertTrue(pins.isPinned("t2", pulse))
    pins.pin("t2", pulse.copy(source = "# v2"))
    assertEquals(listOf("t2"), PinRepository.pinsOf(bridge.state).map { it.thread })
  }

  @Test
  fun aThreadOpenedHereUpdatesItsPins() = runBlocking {
    val bridge = Bridge()
    val pins = PinRepository({ bridge }, ThreadRepositoryTest.FakeGateway(), MemoryCache())
    pins.pin("t1", pulse)
    val items = TranscriptReducer.fromSnapshot(buildJsonObject { put("display_messages", JsonArray(listOf(showCall("pulse", "# Pulse v1"), showCall("pulse", "# Pulse v3")))) }).items
    pins.remember("t1", items)
    assertEquals("# Pulse v3", pins.pins.value.single().artifact!!.source)
  }

  @Test
  fun aFencedBlockPinsByItsContent() {
    val a = Artifact(ArtifactKind.Mermaid, "graph TD\n A-->B")
    assertEquals(a.pinId, Artifact(ArtifactKind.Mermaid, "graph TD\n A-->B").pinId)
    assertTrue(a.pinId != Artifact(ArtifactKind.Mermaid, "graph TD\n A-->C").pinId)
    assertEquals("tool:pulse", pulse.pinId)
  }

  @Test
  fun oldStateWithOneArtifactPinnedTwiceReadsAsOnePin() {
    val pin = { thread: String, at: Long -> buildJsonObject { put("thread", thread); put("ref", "65882c28754f9bd7"); put("kind", "Dashboard"); put("at", at) } }
    val state = buildJsonObject { put(PinRepository.KEY, JsonArray(listOf(pin("t2", 2), pin("t1", 1)))) }
    assertEquals(listOf("t2"), PinRepository.pinsOf(state).map { it.thread })
  }
}
