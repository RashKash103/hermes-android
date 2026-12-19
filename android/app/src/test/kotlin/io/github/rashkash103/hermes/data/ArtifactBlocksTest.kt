package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.ui.artifacts.ArtifactBlocks
import io.github.rashkash103.hermes.ui.artifacts.ArtifactKind
import io.github.rashkash103.hermes.ui.artifacts.ReplyPart
import org.junit.Assert.assertEquals
import org.junit.Test

class ArtifactBlocksTest {
  @Test
  fun plainRepliesStayOnePiece() {
    val text = "No fences here.\n\n```kotlin\nval x = 1\n```"
    assertEquals(listOf(ReplyPart.Text(text)), ArtifactBlocks.split(text))
  }

  @Test
  fun closedFencesOfAKnownKindBecomeArtifacts() {
    val parts = ArtifactBlocks.split(
      "Look:\n\n```mermaid\ngraph TD\n  A --> B\n```\n\nAnd:\n```Vega-Lite\n{\"title\": \"Sales\", \"mark\": \"bar\"}\n```\nDone.",
    )
    assertEquals(5, parts.size)
    assertEquals(ReplyPart.Text("Look:"), parts[0])
    val diagram = (parts[1] as ReplyPart.Block).artifact
    assertEquals(ArtifactKind.Mermaid, diagram.kind)
    assertEquals("graph TD\n  A --> B", diagram.source)
    assertEquals("Diagram", diagram.title)
    assertEquals("graph", diagram.subtitle)
    val chart = (parts[3] as ReplyPart.Block).artifact
    assertEquals(ArtifactKind.VegaLite, chart.kind)
    assertEquals("Sales", chart.title)
    assertEquals("Chart", chart.subtitle)
    assertEquals(ReplyPart.Text("Done."), parts[4])
  }

  @Test
  fun aFenceStillBeingWrittenStaysText() {
    val text = "Here:\n```html\n<p>half"
    assertEquals(listOf(ReplyPart.Text(text)), ArtifactBlocks.split(text))
  }

  @Test
  fun fencesInsideOtherFencesAreLeftAlone() {
    val text = "````markdown\n```html\n<p>x</p>\n```\n````"
    // A four-backtick fence isn't one this parser opens, so neither is its inside.
    assertEquals(1, ArtifactBlocks.split("```md\n```html\n<p>x</p>\n```").size)
    assertEquals(true, ArtifactBlocks.split(text).none { it is ReplyPart.Block })
  }

  @Test
  fun htmlTitlesComeFromTheTitleElement() {
    val part = ArtifactBlocks.split("```html\n<html><head><title>Timer</title></head></html>\n```").single()
    assertEquals("Timer", (part as ReplyPart.Block).artifact.title)
    assertEquals("Web page", part.artifact.subtitle)
  }
}

class ToolArtifactsTest {
  private fun call(key: String, args: String, status: ToolStatus = ToolStatus.Succeeded, output: String? = null) =
    TranscriptItem.Tool(
      key, io.github.rashkash103.hermes.ui.artifacts.ToolArtifacts.TOOL, "",
      io.github.rashkash103.hermes.core.rpc.GatewayJson.parseToJsonElement(args) as kotlinx.serialization.json.JsonObject,
      status, output, null,
    )

  private val doc = """{"title":"Garden plan","kind":"markdown","content":"# Plan"}"""

  @Test
  fun aLiveToolNamesItsArtifactAndTheAppReadsItFromThePlugin() {
    val tools = io.github.rashkash103.hermes.ui.artifacts.ToolArtifacts
    fun releases(key: String, output: String?, status: ToolStatus = ToolStatus.Succeeded) =
      TranscriptItem.Tool(key, "releases", "", null, status, output, null)
    val ok = """{"artifact":{"id":"releases","title":"Releases","kind":"dashboard","version":3},"added":{"title":"Dune"},"tracked":4}"""
    val a = tools.of(releases("r1", ok))!!
    assertEquals(ArtifactKind.Dashboard, a.kind)
    assertEquals("releases", a.id)
    assertEquals("", a.source)
    // An error, a failed call, or a list with no artifact is an ordinary tool row.
    assertEquals(null, tools.of(releases("r2", """{"error":"date must be YYYY-MM-DD"}""")))
    assertEquals(null, tools.of(releases("r3", ok, ToolStatus.Failed)))
    assertEquals(null, tools.of(releases("r4", """{"tracked":[]}""")))
    assertEquals(null, tools.of(releases("r5", """{"artifact":{"id":"../etc","kind":"dashboard"}}""")))
    // Each call is the next version of the same artifact.
    val items = listOf(releases("r1", ok), releases("r2", ok))
    assertEquals(mapOf("r1" to 1, "r2" to 2), tools.versions(items))
    // Both show the same live dashboard: only the newest is a card.
    assertEquals(setOf("r1"), tools.superseded(items))
    // Pins skip its empty copy in the thread: the plugin's is the one to keep.
    assertEquals(emptyMap<String, Any>(), PinRepository.latest(items))
  }

  @Test
  fun aCallBecomesAnArtifactUnlessItFailed() {
    val a = io.github.rashkash103.hermes.ui.artifacts.ToolArtifacts.of(call("t1", doc))!!
    assertEquals(ArtifactKind.Markdown, a.kind)
    assertEquals("Garden plan", a.title)
    assertEquals("Document", a.subtitle)
    assertEquals(null, io.github.rashkash103.hermes.ui.artifacts.ToolArtifacts.of(call("t2", doc, ToolStatus.Failed)))
    assertEquals(null, io.github.rashkash103.hermes.ui.artifacts.ToolArtifacts.of(call("t3", doc, output = """{"error":"too long"}""")))
    assertEquals(null, io.github.rashkash103.hermes.ui.artifacts.ToolArtifacts.of(call("t4", """{"title":"x","kind":"pdf","content":"x"}""")))
  }

  @Test
  fun revisionsCountByTheIdThePluginGives() {
    val items = listOf(
      call("t1", doc),
      call("t2", """{"title":"Budget","kind":"csv","content":"a,b"}"""),
      // The plugin named the first one from its title: garden-plan.
      call("t3", """{"title":"Garden plan, revised","kind":"markdown","content":"# Plan 2","id":"garden-plan"}"""),
    )
    val versions = io.github.rashkash103.hermes.ui.artifacts.ToolArtifacts.versions(items)
    assertEquals(mapOf("t1" to 1, "t2" to 1, "t3" to 2), versions)
    assertEquals("Version 2", io.github.rashkash103.hermes.ui.artifacts.ToolArtifacts.of(items[2], 2)!!.subtitle.substringAfter("Document · "))
  }

  @Test
  fun idsMatchThePlugins() {
    fun id(json: String) = io.github.rashkash103.hermes.ui.artifacts.ToolArtifacts.id(
      io.github.rashkash103.hermes.core.rpc.GatewayJson.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject,
    )
    assertEquals("q3-sales-costs", id("""{"title":"  Q3: Sales & Costs!  "}"""))
    assertEquals("artifact", id("""{"title":"!!!"}"""))
    assertEquals("xy", id("""{"title":"t","id":"../x y"}"""))
  }
}
