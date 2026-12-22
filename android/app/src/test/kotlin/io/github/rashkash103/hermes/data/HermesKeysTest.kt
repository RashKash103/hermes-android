package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class HermesKeysTest {
  @Test
  fun theFingerprintMatchesTheBridges() {
    // The bridge's keys.Fingerprint("sk-test") and the plugin's are the same.
    assertEquals("f3ab-f2a6", KeyFingerprint.of("sk-test"))
    assertFalse(KeyFingerprint.of("sk-tesT") == "f3ab-f2a6")
  }

  @Test
  fun settingHermesKeysNamesNoPluginAndCarriesOnlyKeys() {
    val r = InstallRequest.hermesKeys(mapOf("ELEVENLABS_API_KEY" to " el-1 "))!!
    val json = r.toJson()
    assertEquals("hermes", json["kind"].toString().trim('"'))
    assertEquals("keys", json["action"].toString().trim('"'))
    assertNull(json["name"])
    assertEquals("el-1", json["keys"]!!.jsonObject["ELEVENLABS_API_KEY"].toString().trim('"'))
    assertNull(InstallRequest.hermesKeys(mapOf("ELEVENLABS_API_KEY" to "  ")))
    assertNull(InstallRequest.hermesKeys(mapOf("ELEVENLABS_API_KEY" to "two\nlines")))
    assertFalse(r.toString().contains("el-1"))
  }

  @Test
  fun theListShowsFingerprintsNeverValues() {
    val keys = GatewayJson.parseToJsonElement(
      """{"keys":[{"name":"ELEVENLABS_API_KEY","group":"voice","set":true,"fingerprint":"f3ab-f2a6"},
        {"name":"TAVILY_API_KEY","group":"tools","set":false},{"name":"lower","group":"tools","set":true},
        {"name":"XAI_API_KEY","group":"models","set":true,"fingerprint":"<b>"}]}""",
    ).jsonObject["keys"]!!.let { it as kotlinx.serialization.json.JsonArray }.mapNotNull { HermesKey.parse(it.jsonObject) }
    assertEquals(listOf("ELEVENLABS_API_KEY", "TAVILY_API_KEY", "XAI_API_KEY"), keys.map { it.name })
    assertEquals(HermesKey("ELEVENLABS_API_KEY", "voice", true, "f3ab-f2a6"), keys[0])
    assertNull(keys[2].fingerprint)
  }
}
