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
