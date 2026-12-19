package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import java.io.IOException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

class DashboardFormsTest {
  private val gateway = ThreadRepositoryTest.FakeGateway()

  private fun broadcast(event: String, session: String) =
    GatewayEvent("plugin.hermes-android.$event", null, buildJsonObject { put("session_id", session) }, null, null, null)

  init {
    gateway.handlers["session.transcript"] = {
      buildJsonObject {
        put(
          "rows",
          buildJsonArray {
            add(buildJsonObject { put("role", "user"); put("text", "Form …") })
            add(buildJsonObject { put("role", "assistant"); put("text", "Added Mickey 17.") })
          },
        )
      }
    }
  }

  @Test
  fun followsTheTurnToHermesReply() = runBlocking {
    val sent = mutableListOf<Pair<String, String>>()
    val forms = DashboardForms(gateway) { session, text, id ->
      sent += session to text
      check(id.startsWith("form_"))
      // Another thread's turn ends first; then this one asks for approval, then ends.
      gateway.events.emit(broadcast("turn.ended", "other"))
      gateway.events.emit(broadcast("prompt.opened", "s1"))
      gateway.events.emit(broadcast("turn.ended", "s1"))
    }
    val statuses = forms.submit("s1", "hello").toList()
    assertEquals(listOf("s1" to "hello"), sent)
    assertEquals(
      listOf(FormStatus.Sending, FormStatus.Working(), FormStatus.Working(needsYou = true), FormStatus.Done("Added Mickey 17.")),
      statuses,
    )
  }

  @Test
  fun aRefusalFailsWithTheBridgesWords() = runBlocking {
    val forms = DashboardForms(gateway) { _, _, _ -> throw IOException("Slash commands can't be sent from here.") }
    assertEquals(
      listOf(FormStatus.Sending, FormStatus.Failed("Slash commands can't be sent from here.")),
      forms.submit("s1", "/yolo").toList(),
    )
  }
}
