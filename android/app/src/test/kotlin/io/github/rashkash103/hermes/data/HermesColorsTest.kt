package io.github.rashkash103.hermes.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HermesColorsTest {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val dir = Files.createTempDirectory("colors").toFile()
  private val settings = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { dir.resolve("s.preferences_pb") })

  @After
  fun stop() {
    scope.cancel()
    dir.deleteRecursively()
  }

  @Test
  fun skinRoundTripsThroughSettings() {
    val skin = HermesSkin("ares", mapOf("primary" to "#aa3322"), emptyMap(), mapOf("primary" to "#ff8866"))
    val back = HermesSkin.decode(skin.encode())!!
    assertEquals("ares", back.name)
    assertEquals("#aa3322", back.accent(dark = false))
    assertEquals("#ff8866", back.accent(dark = true))
    assertNull(HermesSkin.decode("not json"))
  }

  @Test
  fun offByDefaultAndKeptWhenUnpairing() = runBlocking {
    assertFalse(settings.useHermesColors.first())
    settings.savePairing(BridgeCredentials("https://bridge.example", "d1"))
    settings.setUseHermesColors(true)
    settings.cacheSkin(HermesSkin("ares", mapOf("primary" to "#aa3322"), emptyMap(), emptyMap()))
    settings.clear()
    assertTrue(settings.useHermesColors.first())
    // The skin belongs to the Hermes this phone was paired with.
    assertNull(settings.cachedSkin.first())
    assertNull(settings.currentCredentials())
  }

  @Test
  fun thinkingWordsOnFacesOffAndBothKeptWhenUnpairing() = runBlocking {
    assertEquals(ThinkingStyle(words = true, faces = false), settings.thinkingStyle.first())
    settings.setThinkingWords(false)
    settings.setThinkingFaces(true)
    settings.clear()
    assertEquals(ThinkingStyle(words = false, faces = true), settings.thinkingStyle.first())
  }

  @Test
  fun globalEventsCachesTheSkinAndStartsFromIt() = runBlocking {
    val gw = ThreadRepositoryTest.FakeGateway()
    val first = GlobalEvents(gw, scope, settings)
    // Let the collectors subscribe before the event goes out.
    withTimeout(5_000) { while (gw.events.subscriptionCount.value == 0) kotlinx.coroutines.delay(10) }
    gw.events.emit(
      GatewayEvent("skin.changed", "", GatewayJson.parseToJsonElement("""{"name":"ares","colors":{"primary":"#aa3322"}}""").jsonObject, null, null, null),
    )
    withTimeout(5_000) { while (settings.cachedSkin.first() == null) kotlinx.coroutines.delay(10) }
    assertEquals("ares", first.state.value.skin?.name)
    val next = GlobalEvents(ThreadRepositoryTest.FakeGateway(), scope, settings)
    withTimeout(5_000) { while (next.state.value.skin == null) kotlinx.coroutines.delay(10) }
    assertEquals("#aa3322", next.state.value.skin?.accent(dark = false))
  }

  @Test
  fun globalEventsKeepsEachRunningThreadsThinkingPhrase() = runBlocking {
    val gw = ThreadRepositoryTest.FakeGateway()
    val global = GlobalEvents(gw, scope, settings)
    withTimeout(5_000) { while (gw.events.subscriptionCount.value == 0) kotlinx.coroutines.delay(10) }
    fun ev(type: String, sid: String, json: String = "{}") =
      GatewayEvent(type, sid, GatewayJson.parseToJsonElement(json).jsonObject, 1, null, null)

    gw.events.emit(ev("thinking.delta", "a", """{"text":"(⚔) forging..."}"""))
    gw.events.emit(ev("thinking.delta", "b", """{"text":"(◔_◔) musing..."}"""))
    withTimeout(5_000) { while (global.state.value.thinking.size < 2) kotlinx.coroutines.delay(10) }
    assertEquals("(⚔) forging...", global.state.value.thinking["a"])

    gw.events.emit(ev("thinking.delta", "a", """{"text":""}"""))
    gw.events.emit(ev("message.complete", "b"))
    withTimeout(5_000) { while (global.state.value.thinking.isNotEmpty()) kotlinx.coroutines.delay(10) }
  }
}
