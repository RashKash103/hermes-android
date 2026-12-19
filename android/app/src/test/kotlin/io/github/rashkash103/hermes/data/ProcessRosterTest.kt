package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** process.list filling in the processes sheet: shapes from tui_gateway/contracts/tools_commands.py. */
class ProcessRosterTest {
  private fun obj(json: String): JsonObject = GatewayJson.parseToJsonElement(json).jsonObject

  private var seq = 0L

  private fun out(chunk: String) =
    GatewayEvent("agent.terminal.output", "s1", obj("""{"process_id":"p1","chunk":"$chunk"}"""), ++seq, "e", 1)

  @Test
  fun theListNamesTheCommandAndLaterOutputKeepsIt() {
    val t = TranscriptReducer.apply(Transcript(sessionId = "s1"), out("a\\n"), now = 0)
    val listed = TranscriptReducer.processRoster(
      t,
      obj("""{"processes":[{"session_id":"p1","command":"npm run dev","status":"running","output_tail":"a\n"}]}"""),
    )
    val more = TranscriptReducer.apply(listed, out("b\\n"), now = 0)
    val p = more.processes.getValue("p1")
    assertEquals("npm run dev", p.command)
    assertEquals("a\nb\n", p.output)
    assertTrue(p.open)
  }

  @Test
  fun aProcessTheAppNeverSawComesWithItsTail() {
    val t = TranscriptReducer.processRoster(
      Transcript(sessionId = "s1"),
      obj("""{"processes":[{"session_id":"p2","command":"make","status":"exited","exit_code":2,"output_tail":"error: no rule"}]}"""),
    )
    val p = t.processes.getValue("p2")
    assertFalse(p.open)
    assertEquals(2, p.exitCode)
    assertEquals("error: no rule", p.output)
  }
}
