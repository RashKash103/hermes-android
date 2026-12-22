package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessageHitTest {
  @Test
  fun marksBecomeRanges() {
    val (text, ranges) = MessageHit.marks("Plant the >>>tomatoes<<< by the >>>fence<<<.")
    assertEquals("Plant the tomatoes by the fence.", text)
    assertEquals(listOf("tomatoes", "fence"), ranges.map { text.substring(it) })
    // A stray marker is dropped, and lines join.
    assertEquals("a b\nc".replace('\n', ' ') to emptyList<IntRange>(), MessageHit.marks("a <<<b\nc"))
  }

  @Test
  fun readsWhatThePluginSends() {
    val hit = MessageHit.parse(GatewayJson.parseToJsonElement("""{"row_id":2,"session_id":"s1","title":"Garden","role":"user","snippet":"x","timestamp":17.5}""").jsonObject)!!
    assertEquals(MessageHit(2, "s1", "Garden", true, "x", 17.5), hit)
    assertNull(MessageHit.parse(GatewayJson.parseToJsonElement("""{"session_id":"","snippet":"x"}""").jsonObject))
  }
}
