package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import kotlinx.coroutines.test.runCurrent
import org.junit.Test

class GlobalEventsTest {
  private fun ev(type: String, json: String) = GatewayEvent(type, "", GatewayJson.parseToJsonElement(json).jsonObject, null, null, null)

  private fun reduce(vararg events: GatewayEvent) = events.fold(GlobalState(), GlobalEvents::reduce)

  @Test
  fun skinFromReadyThenChanges() {
    var s = reduce(ev("gateway.ready", """{"skin":{"name":"default","colors":{"banner_title":"#FFD700"}}}"""))
    assertEquals("#FFD700", s.skin?.accent(dark = false))
    s = GlobalEvents.reduce(s, ev("skin.changed", """{"name":"ares","colors":{"primary":"#aa3322"},"dark_colors":{"primary":"#ff8866"}}"""))
    assertEquals("#aa3322", s.skin?.accent(dark = false))
    assertEquals("#ff8866", s.skin?.accent(dark = true))
  }

  @Test
  fun skinIgnoresNonHexColours() {
    assertNull(reduce(ev("skin.changed", """{"name":"x","colors":{"primary":"red"}}""")).skin?.accent(false))
  }

  @Test
  fun challengeNeedsAnHttpsUrl() {
    assertNull(reduce(ev("free_tier.challenge", """{"url":"javascript:x"}""")).challengeUrl)
    assertEquals("https://p.example/c", reduce(ev("free_tier.challenge", """{"url":"https://p.example/c"}""")).challengeUrl)
  }

  @Test
  fun setupErrorClearsWhenSetupSucceeds() {
    val s = reduce(ev("setup.ready", """{"ok":false,"error":"No provider"}"""), ev("setup.ready", """{"ok":true}"""))
    assertNull(s.setupError)
  }

  @Test
  fun displayAndRefreshSignals() {
    val s = reduce(
      ev("display.status", """{"running":true}"""),
      ev("display.lease", """{"lease":{"holder":"human"}}"""),
      ev("cron.changed", "{}"),
      ev("cron.changed", "{}"),
      ev("plugin.kanban.moved", """{"card":"1"}"""),
    )
    assertEquals(HermesDisplay(running = true, heldByHuman = true), s.display)
    assertEquals(2, s.cronVersion)
    assertEquals(setOf("kanban.moved"), s.pluginBroadcasts.keys)
  }

  @Test
  fun aStaleSignInShowsUntilPutAwayAndComesBackIfItFailsAgain() {
    val stale = """{"provider":"openai-codex","provider_label":"OpenAI Codex","status":"stale","reason":"refresh_rejected","cli_command":"hermes auth add openai-codex","checked_at":1.0}"""
    var s = GlobalEvents.reduce(GlobalState(), ev("provider.auth.changed", stale))
    val a = s.staleAuth.single()
    assertEquals("OpenAI Codex", a.label)
    assertEquals("its renewal was refused", a.why)
    assertEquals("hermes auth add openai-codex", a.command)
    s = s.copy(dismissedAuth = s.dismissedAuth + "openai-codex")
    assertEquals(emptyList<ProviderAuth>(), s.staleAuth)
    // Renewed, then stale once more: shown again.
    s = GlobalEvents.reduce(s, ev("provider.auth.changed", stale.replace("\"stale\"", "\"healthy\"")))
    assertEquals(emptyList<ProviderAuth>(), s.staleAuth)
    s = GlobalEvents.reduce(s, ev("provider.auth.changed", stale))
    assertEquals(listOf("openai-codex"), s.staleAuth.map { it.provider })
  }

  @Test
  fun signInsAreReadOnConnectAndRecheckedOnAsk() = kotlinx.coroutines.test.runTest(kotlinx.coroutines.test.UnconfinedTestDispatcher()) {
    val g = ThreadRepositoryTest.FakeGateway()
    g.handlers["provider.auth.status"] = {
      GatewayJson.parseToJsonElement("""{"providers":[{"provider":"nous","provider_label":"Nous Portal","status":"stale","reason":"expired_no_refresh","cli_command":"hermes auth add nous","checked_at":1.0}]}""")
    }
    g.handlers["provider.auth.refresh"] = {
      GatewayJson.parseToJsonElement("""{"health":{"provider":"nous","provider_label":"Nous Portal","status":"healthy","cli_command":"","checked_at":2.0}}""")
    }
    val global = GlobalEvents(g, backgroundScope)
    g.events.emit(ev("gateway.ready", "{}"))
    runCurrent()
    assertEquals(listOf("Nous Portal"), global.state.value.staleAuth.map { it.label })
    assertEquals(true, global.recheckAuth("nous"))
    assertEquals(emptyList<ProviderAuth>(), global.state.value.staleAuth)
  }
}
