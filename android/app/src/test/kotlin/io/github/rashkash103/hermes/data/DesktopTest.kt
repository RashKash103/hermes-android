package io.github.rashkash103.hermes.data

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopTest {
  private fun gateway(vararg replies: Pair<String, String>) = ThreadRepositoryTest.FakeGateway().apply {
    replies.forEach { (method, json) -> handlers[method] = { Json.parseToJsonElement(json) as JsonElement } }
  }

  @Test
  fun readsWhatHermesSaysOfItsDesktop() = runTest {
    val g = gateway(
      "display.status" to """{"supported":true,"installed":false,"missing":["Xvnc","xfce4-session"],"running":false,"blocker":null,"geometry":"1280x800","lease":{"holder":"human"}}""",
    )
    val s = DesktopRepository(g).status()
    assertEquals(listOf("Xvnc", "xfce4-session"), s.missing)
    assertTrue(!s.installed && !s.running && s.personDriving)
  }

  @Test
  fun aGrabIsAPictureHeldBackOrNothing() = runTest {
    val jpeg = byteArrayOf(-1, -40, -1, 1, 2, 3)
    val b64 = java.util.Base64.getEncoder().encodeToString(jpeg)
    val picture = DesktopRepository(gateway("display.thumbnail" to """{"data_url":"data:image/jpeg;base64,$b64"}""")).frame()
    assertArrayEquals(jpeg, (picture as DesktopFrame.Picture).jpeg)
    assertEquals(DesktopFrame.Held, DesktopRepository(gateway("display.thumbnail" to """{"data_url":null,"suppressed":"human_has_control"}""")).frame())
    assertEquals(DesktopFrame.Off, DesktopRepository(gateway("display.thumbnail" to """{"data_url":null}""")).frame())
    assertEquals(DesktopFrame.Off, DesktopRepository(gateway("display.thumbnail" to """{"data_url":"https://elsewhere.example/x.jpg"}""")).frame())
  }
}
