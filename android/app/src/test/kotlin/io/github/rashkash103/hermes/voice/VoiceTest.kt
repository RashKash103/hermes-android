package io.github.rashkash103.hermes.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class SpeechTest {
  @Test
  fun aReplyIsSaidWithoutItsMarkup() {
    val said = Speech.clean(
      """
      ## Plan
      **Peas** do well in March. See [the guide](https://example.com/peas).
      - Spinach
      - Onions
      ```
      plant(peas)
      ```
      """.trimIndent(),
    )
    assertEquals("Plan. Peas do well in March. See the guide. Spinach. Onions. There's code in the chat.", said)
  }

  @Test
  fun aStreamingReplyIsHandedOverASentenceAtATimeAndCut() {
    val reply = SpokenReply()
    assertEquals(emptyList<String>(), reply.next("Peas do well", final = false))
    assertEquals(listOf("Peas do well in March."), reply.next("Peas do well in March. Spin", final = false))
    assertEquals(listOf("Spinach too."), reply.next("Peas do well in March. Spinach too.", final = true))
    val long = SpokenReply()
    val words = (1..40).joinToString(" ") { "word" }
    val said = long.next("$words. $words. $words.", final = true)
    assertEquals(listOf("$words.", "$words.", Speech.FULL_ANSWER), said)
    assertTrue(long.done)
  }

  @Test
  fun goodbyeEndsTheCall() {
    assertTrue(Speech.isStop("Goodbye!"))
    assertTrue(Speech.isStop("OK, hang up."))
    assertFalse(Speech.isStop("Say goodbye to Sam for me"))
  }
}

class VadTest {
  private fun frames(ms: Int, level: Double): List<ShortArray> = List(ms / 20) { f ->
    ShortArray(320) { i -> (level * sin(2 * PI * 200 * (f * 320 + i) / 16000.0)).toInt().toShort() }
  }

  @Test
  fun hearsAnUtteranceFromStartToTheQuietAfterIt() {
    val vad = Vad(silenceMs = 600)
    val events = (frames(500, 50.0) + frames(800, 8000.0) + frames(700, 50.0)).mapNotNull { vad.feed(it) }
    assertEquals(Vad.Event.Started, events.first())
    val ended = events.last() as Vad.Event.Ended
    // The speech, the pre-roll before it and the quiet that ended it.
    assertTrue(ended.pcm.size in 16 * (800 + 600) until 16 * (800 + 300 + 700))
  }

  @Test
  fun theCallsOwnVoiceNeedsMoreToCountAsTheUser() {
    val vad = Vad()
    frames(500, 50.0).forEach { vad.feed(it) }
    assertNull(frames(400, 1300.0).firstNotNullOfOrNull { vad.feed(it, loud = true) })
    assertEquals(Vad.Event.Started, frames(400, 1300.0).firstNotNullOfOrNull { vad.feed(it) })
  }

  @Test
  fun wavHasAHeaderHermesReads() {
    val w = wav(ShortArray(16000))
    assertEquals("RIFF", String(w, 0, 4))
    assertEquals("WAVE", String(w, 8, 4))
    assertEquals(44 + 32000, w.size)
  }
}

class LiveWireTest {
  private fun json(s: String) = Json.parseToJsonElement(s).jsonObject

  @Test
  fun theFramelessCallGetsItsOwnShapes() {
    val append = json("""{"type":"session.commentary.append","event_id":"say_1","delegation_id":"d1","content":"${"é".repeat(300)}"}""")
    val frames = LiveWire.encode(frameless = true, append)
    assertEquals(2, frames.size)
    assertEquals("delegation.context.append", frames[0]["type"]!!.jsonPrimitive.content)
    assertEquals("d1", frames[0]["delegation_item_id"]!!.jsonPrimitive.content)
    assertEquals("speakable", frames[0]["channel"]!!.jsonPrimitive.content)
    assertEquals("say_1_1", frames[1]["event_id"]!!.jsonPrimitive.content)
    assertTrue(frames.all { it["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content.toByteArray().size <= 500 })
    assertEquals(listOf(append), LiveWire.encode(frameless = false, append))
    assertEquals("input_audio.pause", LiveWire.encode(true, json("""{"type":"session.input_audio.mute"}"""))[0]["type"]!!.jsonPrimitive.content)
  }

  @Test
  fun framelessEventsReadAsTheLiveApis() {
    val d = LiveWire.decode(json("""{"type":"delegation.created","item":{"type":"delegation","target":"client","id":"d9"}}"""))
    assertEquals("session.delegation.created", d["type"]!!.jsonPrimitive.content)
    assertEquals("d9", d["delegation"]!!.jsonObject["id"]!!.jsonPrimitive.content)
    val server = LiveWire.decode(json("""{"type":"delegation.created","item":{"type":"delegation","target":"server","id":"d9"}}"""))
    assertEquals("delegation.ignored", server["type"]!!.jsonPrimitive.content)
    val t = LiveWire.decode(json("""{"type":"input_transcript.added","item":{"text":"hi"},"end_ms":40}"""))
    assertEquals("hi", t["delta"]!!.jsonPrimitive.content)
  }
}

class LiveConversationTest {
  private var clock = 0L
  private val sent = ArrayList<JsonObject>()
  private val turns = ArrayList<Pair<String, String>>()
  private val talk = LiveConversation(send = { sent += it }, submit = { p, c -> turns += p to c }, now = { clock })

  private fun event(s: String) = talk.onEvent(Json.parseToJsonElement(s).jsonObject)
  private fun user(text: String) = event("""{"type":"session.input_transcript.delta","delta":"$text","end_ms":$clock}""")
  private fun voice(text: String) = event("""{"type":"session.output_transcript.delta","delta":"$text","end_ms":$clock}""")
  private fun said() = sent.filter { it["type"]!!.jsonPrimitive.content == "session.commentary.append" }.map { it["content"]!!.jsonPrimitive.content }

  @Test
  fun aHandOffBecomesTheUsersWordsAndTheAnswerGoesBackWhenTheFloorIsFree() {
    talk.greet("Hey there.")
    event("""{"type":"session.started","session":{"id":"s"}}""")
    assertEquals(listOf("Hey there."), said())
    clock = 1_000
    user("Book a table ")
    user("for two at seven.")
    clock = 1_500
    voice("Sure, one moment.")
    event("""{"type":"session.delegation.created","delegation":{"id":"d1","type":"delegation","target":"client"}}""")
    assertEquals("Book a table for two at seven.", turns.single().first)
    assertTrue(turns.single().second.contains("User: Book a table for two at seven.\nVoice assistant: Sure, one moment."))

    talk.onReply(Reply("Booked for 7pm at Nopa. Confirmation is in your email.", final = true, approval = false, tool = null))
    clock = 2_000
    talk.tick()
    // The voice was still talking.
    assertEquals(1, said().size)
    clock = 3_000
    talk.tick()
    assertEquals("Booked for 7pm at Nopa. Confirmation is in your email.", said().last())
    val handed = sent.last()
    assertEquals("d1", handed["delegation_id"]!!.jsonPrimitive.content)
  }

  @Test
  fun aHandOffBeforeTheWordsLandWaitsForThem() {
    event("""{"type":"session.delegation.created","delegation":{"id":"d1","type":"delegation","target":"client"}}""")
    assertTrue(turns.isEmpty())
    clock = 500
    user("What's the weather?")
    clock = 1_600
    talk.tick()
    assertEquals("What's the weather?", turns.single().first)
  }

  @Test
  fun whatHermesIsDoingWaitsForTheUserToSpeak() {
    clock = 1_000
    user("Check the logs.")
    event("""{"type":"session.delegation.created","delegation":{"id":"d1","type":"delegation","target":"client"}}""")
    talk.onReply(Reply("", final = false, approval = true, tool = "Reading build.log"))
    assertTrue(sent.none { it["type"]!!.jsonPrimitive.content == "session.thinking.append" })
    clock = 3_000
    talk.tick()
    assertTrue(said().last().contains("OK for a step"))
    user("How's it going?")
    assertTrue(sent.last()["content"]!!.jsonPrimitive.content.contains("Reading build.log"))
  }

  @Test
  fun theCallEndsWhenGptLiveClosesIt() {
    assertEquals("idle_timeout", event("""{"type":"session.closed","reason":"idle_timeout"}"""))
  }
}

class ReplyThinkingTest {
  @org.junit.Test
  fun aReplyCarriesOnlyThisTurnsThinking() {
    val t = io.github.rashkash103.hermes.data.Transcript(
      "s",
      items = listOf(
        io.github.rashkash103.hermes.data.TranscriptItem.User("u1", "First"),
        io.github.rashkash103.hermes.data.TranscriptItem.Thinking("t1", "Old thought", streaming = false),
        io.github.rashkash103.hermes.data.TranscriptItem.Assistant("a1", "Done", streaming = false),
        io.github.rashkash103.hermes.data.TranscriptItem.User("u2", "Run the tests"),
        io.github.rashkash103.hermes.data.TranscriptItem.Thinking("t2", " The suite is in tests/, so run it there. ", streaming = true),
      ),
      running = true,
    )
    org.junit.Assert.assertEquals("The suite is in tests/, so run it there.", Reply.of(t).thinking)
    org.junit.Assert.assertNull(Reply.of(t.copy(items = t.items.dropLast(1))).thinking)
  }
}
