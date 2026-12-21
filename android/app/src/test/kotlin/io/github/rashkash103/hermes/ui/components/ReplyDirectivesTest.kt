package io.github.rashkash103.hermes.ui.components

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.ui.artifacts.ArtifactBlocks
import io.github.rashkash103.hermes.ui.artifacts.ReplyPart
import io.github.rashkash103.hermes.ui.artifacts.TranscriptDirective
import io.github.rashkash103.hermes.ui.artifacts.TranscriptDirectives
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyDirectivesTest {
  @Test
  fun aReplySplitsAroundTheDirectivesTheAppDraws() {
    val parts = ArtifactBlocks.split(
      """
      Miami is overcast.

      ::preview{file="/opt/data/cache/scratch/forecast.html" height='400'}
      Want more? ::followups{title="Next" q1="Tomorrow?" q2="Next week?"} Or ask.
      std::vector and ::unknown{a="1"} stay text, and so does ::preview{file="half
      ```
      ::preview{file="in-code.html"}
      ```
      """.trimIndent(),
    )
    val kinds = parts.map { it::class.simpleName }
    assertEquals(listOf("Text", "Directive", "Text", "Directive", "Text"), kinds)
    val preview = (parts[1] as ReplyPart.Directive).directive
    assertEquals(TranscriptDirective("preview", mapOf("file" to "/opt/data/cache/scratch/forecast.html", "height" to "400"), preview.source), preview)
    assertEquals("Want more?", (parts[2] as ReplyPart.Text).markdown.lines().last())
    val tail = (parts[4] as ReplyPart.Text).markdown
    assertTrue(tail.startsWith("Or ask."))
    assertTrue(tail.contains("std::vector and ::unknown{a=\"1\"} stay text"))
    assertTrue(tail.contains("::preview{file=\"half"))
    assertTrue(tail.contains("::preview{file=\"in-code.html\"}"))
  }

  @Test
  fun anAvatarLeavesNothingBehind() {
    assertEquals(listOf(ReplyPart.Text("Hi.")), ArtifactBlocks.split("::avatar{mood=\"happy\"}\nHi."))
  }

  @Test
  fun attributesAreLowercasedAndUnwrapped() {
    assertEquals(
      mapOf("otherlabel" to "Other", "url" to "https://x.example/a"),
      TranscriptDirectives.attrs("""otherLabel="Other" url="<https://x.example/a>""""),
    )
    assertNull(TranscriptDirectives.segment("no directives here"))
  }

  @Test
  fun followupsTakeTheirOrderSubtitlesAndBadges() {
    val f = followups(
      mapOf(
        "q10" to "Ten", "q2" to "Two", "q1" to " One ", "q3" to " ", "d2" to "dim two",
        "label" to "1:duur:~10 min; 2:best; 2:risk:ignored", "risky" to "3",
      ),
    )
    assertEquals(listOf("One", "Two", "Ten"), f.map { it.text })
    assertEquals(Followup("One", null, "~10 min", Tone.Warning), f[0])
    assertEquals(Followup("Two", "dim two", "Best", Tone.Accent), f[1])
    assertEquals(Followup("Ten", null, "Risky", Tone.Destructive), f[2])
  }

  @Test
  fun echartsBecomesAVegaLiteChart() {
    val spec = GatewayJson.parseToJsonElement(
      EChartsSpec.toVegaLite(mapOf("labels" to "Mon,Tue,Wed", "series" to "Sales:bar:1,2,3;Cost:line:1..3", "title" to "Week")).getOrThrow(),
    ).jsonObject
    assertEquals("\"Week\"", spec["title"].toString())
    val rows = (spec["data"] as JsonObject)["values"] as JsonArray
    assertEquals(6, rows.size)
    assertEquals(2, (spec["layer"] as JsonArray).size)
    val pie = GatewayJson.parseToJsonElement(EChartsSpec.toVegaLite(mapOf("labels" to "a b", "values" to "1 2", "type" to "pie")).getOrThrow()).jsonObject
    assertEquals("\"arc\"", (pie["mark"] as JsonObject)["type"].toString())
    assertTrue(EChartsSpec.toVegaLite(mapOf("labels" to "a,b", "values" to "1")).exceptionOrNull()!!.message!!.contains("1 values for 2 labels"))
    assertTrue(EChartsSpec.toVegaLite(mapOf("labels" to "a", "values" to "x")).isFailure)
    assertTrue(EChartsSpec.toVegaLite(mapOf("labels" to "a", "values" to "1", "type" to "radar")).isFailure)
    assertTrue(EChartsSpec.toVegaLite(mapOf("labels" to "1..5000", "values" to "1")).isFailure)
  }
}
