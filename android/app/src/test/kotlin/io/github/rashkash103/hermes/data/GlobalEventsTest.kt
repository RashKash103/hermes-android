package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
