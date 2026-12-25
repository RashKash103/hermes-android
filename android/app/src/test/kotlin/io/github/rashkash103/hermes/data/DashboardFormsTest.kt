package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import java.io.IOException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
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
  fun aDashboardWithNoThreadKeepsToOneItStarts() = runBlocking {
    val kept = HashMap<String, String>()
    val threads = object : FormThreads {
      override fun get(artifactId: String) = kept[artifactId]

      override fun put(artifactId: String, sessionId: String) {
        kept[artifactId] = sessionId
      }
    }
    var made = 0
    gateway.handlers["session.create"] = { buildJsonObject { put("session_id", "new${++made}") } }
    val sent = mutableListOf<String>()
    val forms = DashboardForms(gateway, threads = threads) { session, _, _ ->
      sent += session
      gateway.events.emit(broadcast("turn.ended", session))
    }
    forms.submit(null, "track Dune", "releases").toList()
    forms.submit(null, "track Arrival", "releases").toList()
    assertEquals(listOf("new1", "new1"), sent)
    assertEquals(1, made)
    // Sent from its thread, the dashboard remembers that thread instead.
    forms.submit("s9", "track Heat", "releases").toList()
    forms.submit(null, "track Ran", "releases").toList()
    assertEquals(listOf("new1", "new1", "s9", "s9"), sent)
    assertEquals("s9", forms.threadFor(null, "releases"))
  }

  @Test
  fun aDeletedThreadGivesWayToANewOne() = runBlocking {
    val kept = HashMap<String, String>()
    val threads = object : FormThreads {
      override fun get(artifactId: String) = kept[artifactId]

      override fun put(artifactId: String, sessionId: String) {
        kept[artifactId] = sessionId
      }
    }
    gateway.handlers["session.create"] = { buildJsonObject { put("session_id", "fresh") } }
    val sent = mutableListOf<String>()
    val forms = DashboardForms(gateway, threads = threads) { session, _, _ ->
      sent += session
      if (session == "deleted") throw io.github.rashkash103.hermes.core.bridge.BridgeException(404, "not_found", "no such thread")
      gateway.events.emit(broadcast("turn.ended", session))
    }
    val statuses = forms.submit("deleted", "track Dune", "releases").toList()
    assertEquals(listOf("deleted", "fresh"), sent)
    assertEquals(FormStatus.Done("Added Mickey 17."), statuses.last())
    assertEquals("fresh", forms.threadFor(null, "releases"))
  }

  @Test
  fun aRefusalFailsWithTheBridgesWords() = runBlocking {
    val forms = DashboardForms(gateway) { _, _, _ -> throw IOException("Slash commands can't be sent from here.") }
    assertEquals(
      listOf(FormStatus.Sending, FormStatus.Failed("Slash commands can't be sent from here.")),
      forms.submit("s1", "/yolo").toList(),
    )
  }

  @Test
  fun aSubmissionOutlivesItsFormAndCanBeDismissed() = runBlocking {
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
    val go = kotlinx.coroutines.CompletableDeferred<Unit>()
    val forms = DashboardForms(gateway, scope) { _, _, _ -> go.await() }
    forms.start("k", "s1", "hello")
    // The form scrolled away and came back: it reads the same status, not a blank form.
    kotlinx.coroutines.withTimeout(WAIT) { forms.status("k").first { it == FormStatus.Sending } }
    go.complete(Unit)
    kotlinx.coroutines.withTimeout(WAIT) { forms.status("k").first { it == FormStatus.Working() } }
    gateway.events.emit(broadcast("turn.ended", "s1"))
    assertEquals(FormStatus.Done("Added Mickey 17."), kotlinx.coroutines.withTimeout(WAIT) { forms.status("k").first { it is FormStatus.Done } })
    forms.dismiss("k")
    assertEquals(null, forms.status("k").first())
    scope.cancel()
  }

  @Test
  fun aFormWithNothingOnRecordShowsHermesWorkingInItsThread() = runBlocking {
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
    gateway.handlers["session.active_list"] = {
      kotlinx.serialization.json.Json.parseToJsonElement("""{"sessions":[{"id":"s1","status":"working"},{"id":"s2","status":"idle"}]}""")
    }
    val forms = DashboardForms(gateway, scope) { _, _, _ -> }
    forms.followIfWorking("idle", "s2")
    forms.followIfWorking("k", "s1")
    kotlinx.coroutines.withTimeout(WAIT) { forms.status("k").first { it == FormStatus.Working() } }
    gateway.events.emit(broadcast("turn.ended", "s1"))
    kotlinx.coroutines.withTimeout(WAIT) { forms.status("k").first { it is FormStatus.Done } }
    assertEquals(null, forms.status("idle").first())
    scope.cancel()
  }

  private companion object {
    /** Ends as soon as the status comes; long only for a busy machine running the suites side by side. */
    const val WAIT = 30_000L
  }
}
