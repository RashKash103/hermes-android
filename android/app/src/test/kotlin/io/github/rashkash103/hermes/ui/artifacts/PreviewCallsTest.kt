package io.github.rashkash103.hermes.ui.artifacts

import io.github.rashkash103.hermes.data.ToolStatus
import io.github.rashkash103.hermes.data.TranscriptItem
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewCallsTest {
  private fun call(url: String, action: String = "open", label: String? = null, status: ToolStatus = ToolStatus.Succeeded, output: String? = null, name: String = "desktop_preview") =
    TranscriptItem.Tool("t1", name, "", buildJsonObject { put("action", action); put("url", url); label?.let { put("label", it) } }, status, output, null)

  @Test
  fun anOpenedPageIsACardEvenFromHistory() {
    val p = PreviewCalls.of(call("/opt/data/workspace/weather/index.html", label = "Weather"))!!
    assertEquals("/opt/data/workspace/weather/index.html" to "Weather", p.url to p.label)
    assertEquals("index.html", PreviewCalls.of(call("weather/index.html"))!!.label)
    assertEquals("https://weather.gov/mfl", PreviewCalls.of(call("weather.gov/mfl"))!!.url)
  }

  private fun stored(call: String) = io.github.rashkash103.hermes.data.TranscriptReducer.fromSnapshot(
    io.github.rashkash103.hermes.core.rpc.GatewayJson.parseToJsonElement(
      """{"session_id":"s","display_messages":[{"role":"tool","name":"tool_call","tool_call_id":"c","args":$call}]}""",
    ) as kotlinx.serialization.json.JsonObject,
  ).items.single() as TranscriptItem.Tool

  @Test
  fun aStoredCallIsTheToolBehindTheBridge() {
    val live = ToolArtifacts.of(stored("""{"calls":[{"name":"show_artifact","arguments":{"title":"Local Weather","kind":"dashboard","refresh":{"script":"w.py"}}}]}"""))!!
    assertEquals(Triple("local-weather", ArtifactKind.Dashboard, ""), Triple(live.id, live.kind, live.source))
    assertEquals("x.html", PreviewCalls.of(stored("""{"name":"desktop_preview","arguments":"{\"action\":\"open\",\"url\":\"x.html\"}"}"""))!!.url)
    // A batch of connector calls, or something unreadable, stays as it came.
    assertEquals("tool_call", stored("""{"calls":[{"name":"a","arguments":{}},{"name":"b","arguments":{}}]}""").name)
    assertEquals("tool_call", stored("""{"calls":"nonsense"}""").name)
  }

  @Test
  fun otherCallsStayTools() {
    assertNull(PreviewCalls.of(call("a.html", action = "close")))
    assertNull(PreviewCalls.of(call("a.html", status = ToolStatus.Failed)))
    assertNull(PreviewCalls.of(call("a.html", output = "{\"error\": \"not found\"}")))
    assertNull(PreviewCalls.of(call("a.html", name = "read_file")))
  }

  @Test
  fun filesAreWhatThePluginHandsOver() {
    for (f in listOf("a.html", "/x/b.HTM", "file:///x/c.png", "shot.jpeg")) assertTrue(f, PreviewCalls.isFile(f))
    for (f in listOf("https://a.test/b.html", "http://localhost:3000", "/x/notes.md", "")) assertFalse(f, PreviewCalls.isFile(f))
  }
}
