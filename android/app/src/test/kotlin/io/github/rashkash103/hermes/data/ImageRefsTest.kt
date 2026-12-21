package io.github.rashkash103.hermes.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ImageRefsTest {
  private val a = "a".repeat(64)
  private val b = "b".repeat(64)
  private val store = "/opt/data/cache/documents/native-inputs"

  @Test
  fun aMessagesPicturesComeOffItsText() {
    assertEquals(
      "Add these to my calendar." to listOf("$store/$a/upload_x.jpg"),
      ImageRefs.split("Add these to my calendar.\n@image:$store/$a/upload_x.jpg"),
    )
    // Several, a quoted one with a space, and the text-only projection's stand-ins.
    assertEquals(
      "Two\nlines" to listOf("$store/$a/one.png", "$store/$b/my shot.png"),
      ImageRefs.split("Two\nlines\n@image:$store/$a/one.png\n@image:`$store/$b/my shot.png`\n[screenshot]\n[screenshot]"),
    )
    // Sent with nothing typed: Hermes' own note goes, as the picture says it.
    assertEquals("" to listOf("$store/$a/upload_y.png"), ImageRefs.split("[User attached image: upload_y.png]\n@image:$store/$a/upload_y.png"))
    // Only trailing lines count: one inside the text is the text.
    val inline = "See @image:$store/$a/x.png above\nthanks"
    assertEquals(inline to emptyList<String>(), ImageRefs.split(inline))
  }

  @Test
  fun aPictureIsKnownByItsHash() {
    assertEquals(a, ImageRefs.digest("$store/$a/upload_x.jpg"))
    assertEquals(a, ImageRefs.digest(ChatImages.LOCAL + a))
    assertEquals(null, ImageRefs.digest("/opt/data/images/$a/x.jpg"))
    assertEquals(null, ImageRefs.digest("$store/abc/x.jpg"))
    assertEquals(null, ImageRefs.digest(ChatImages.LOCAL + "abc"))
  }

  @Test
  fun aSentMessageWithPicturesIsTheStoredOne() {
    val sent = TranscriptReducer.localSubmit(Transcript("s"), "1", "Add these", listOf(ChatImages.LOCAL + a))
    val stored = TranscriptReducer.fromSnapshot(
      io.github.rashkash103.hermes.core.rpc.GatewayJson.parseToJsonElement(
        """{"session_id":"s","display_messages":[{"role":"user","text":"Add these\n@image:$store/$a/upload_x.jpg","row_id":1}]}""",
      ) as kotlinx.serialization.json.JsonObject,
    )
    val user = stored.items.single() as TranscriptItem.User
    assertEquals("Add these" to listOf("$store/$a/upload_x.jpg"), user.text to user.images)
    // Hermes has it now: the phone's own copy of the message goes.
    assertEquals(listOf("row-1"), TranscriptReducer.keepUnsaved(sent, stored).items.map { it.key })
  }
}
