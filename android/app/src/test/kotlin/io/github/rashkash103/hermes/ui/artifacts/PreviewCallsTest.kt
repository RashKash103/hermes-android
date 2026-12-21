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
