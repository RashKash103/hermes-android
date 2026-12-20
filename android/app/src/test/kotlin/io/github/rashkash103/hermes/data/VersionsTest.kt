package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VersionsTest {
  private fun of(json: String) = Versions.hermesOf(GatewayJson.parseToJsonElement(json).jsonObject)

  @Test
  fun hermesVersionFromThePlugin() {
    assertEquals("1.0.8", of("""{"hermes":"1.0.8","commit":"a6a705983d77"}"""))
    assertNull(of("""{"hermes":"unknown","commit":null}"""))
    assertNull(of("{}"))
    assertNull(Versions.hermesOf(null))
  }
}
