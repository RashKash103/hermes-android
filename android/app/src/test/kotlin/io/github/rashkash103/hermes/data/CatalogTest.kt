package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogTest {
  private val sha = "c".repeat(40)

  @Test
  fun aPageParsesWithItsCategoriesAndInstallsPinned() {
    val page = CatalogPage.parse(
      GatewayJson.parseToJsonElement(
        """{"entries":[
          {"name":"home-assistant","title":"Home Assistant","source":"https://github.com/example/plugins#home-assistant","sha":"$sha",
           "tier":"verified","category":"automation","requires_env":["HA_TOKEN"],"docs_url":"javascript:alert(1)"},
          {"name":"","sha":"$sha"},
          {"name":"old","repo":"https://github.com/example/old","sha":"short"}
        ],"total":12,"categories":{"automation":7,"web":5}}""",
      ).jsonObject,
    )
    assertEquals(12, page.total)
    assertEquals(mapOf("automation" to 7, "web" to 5), page.categories)
    assertEquals(listOf("home-assistant", "old"), page.entries.map { it.name })
    val ha = page.entries[0]
    assertEquals("Home Assistant", ha.displayName)
    assertTrue(ha.reviewed)
    assertEquals("", ha.docsUrl)
    assertEquals(listOf("HA_TOKEN"), ha.requiresEnv)
    val r = ha.installRequest()!!
    assertEquals("https://github.com/example/plugins#home-assistant", r.source)
    assertEquals(sha, r.ref)
    assertEquals("home-assistant", r.name)
    // A catalog entry without a full commit isn't installed unpinned.
    assertNull(page.entries[1].installRequest())
    assertEquals("old", page.entries[1].displayName)
  }

  @Test
  fun theRepositoryAsksForOnePage() = runTest {
    var asked: String? = null
    val g = ThreadRepositoryTest.FakeGateway().apply {
      handlers["plugin.hermes-android.catalog"] = { p ->
        asked = p.toString()
        GatewayJson.parseToJsonElement("""{"entries":[],"total":0,"categories":{}}""")
      }
    }
    AdminRepository(g).catalog("  weather radar ", "web", 30)
    assertEquals("""{"query":"weather radar","category":"web","offset":30,"limit":30}""", asked)
  }

  @Test
  fun aPluginsKeysGoWithItsInstallAndNeverHermesOwn() {
    val e = CatalogPage.parse(
      GatewayJson.parseToJsonElement(
        """{"entries":[{"name":"spotify","source":"https://github.com/example/spotify","sha":"$sha",
          "requires_env":["SPOTIFY_CLIENT_ID","OPENAI_API_KEY"],"reserved_env":["OPENAI_API_KEY"]}],"total":1}""",
      ).jsonObject,
    ).entries.single()
    assertEquals(listOf("SPOTIFY_CLIENT_ID"), e.settableEnv)
    val r = e.installRequest()!!.withKeys(mapOf("SPOTIFY_CLIENT_ID" to "  spot-1 ", "OTHER_KEY" to " "))!!
    assertEquals(
      """{"kind":"plugin","action":"add","name":"spotify","source":"https://github.com/example/spotify","ref":"$sha","keys":{"SPOTIFY_CLIENT_ID":"spot-1"}}""",
      r.toJson().toString(),
    )
    // The values never reach a log line.
    assertTrue("spot-1" !in r.toString())
    assertNull(e.installRequest()!!.withKeys(mapOf("lower" to "x")))
    assertNull(e.installRequest()!!.withKeys(mapOf("A_KEY" to "two\nlines")))
  }

  @Test
  fun settingAnInstalledPluginsKeys() {
    val r = InstallRequest.pluginKeys("notes-sync", mapOf("NOTES_SYNC_TOKEN" to "tok", "NOTES_SYNC_URL" to ""))!!
    assertEquals("""{"kind":"plugin","action":"keys","name":"notes-sync","keys":{"NOTES_SYNC_TOKEN":"tok"}}""", r.toJson().toString())
    // Nothing typed: nothing to send.
    assertNull(InstallRequest.pluginKeys("notes-sync", mapOf("NOTES_SYNC_TOKEN" to " ")))
    val keys = GatewayJson.parseToJsonElement(
      """{"keys":[{"name":"NOTES_SYNC_TOKEN","description":"From settings","url":"http://x","required":true,"set":true},
        {"name":"OPENAI_API_KEY","required":false,"set":false,"refused":"Hermes reads it itself."},{"name":""}]}""",
    ).jsonObject["keys"]!!.let { arr -> (arr as kotlinx.serialization.json.JsonArray).map { PluginKey.parse(it.jsonObject) } }
    assertEquals(PluginKey("NOTES_SYNC_TOKEN", "From settings", "", required = true, set = true, refused = null), keys[0])
    assertEquals("Hermes reads it itself.", keys[1]!!.refused)
    assertNull(keys[2])
  }

  @Test
  fun picturesAndTheReadmeParse() {
    val p = CatalogPlugin.parse(
      GatewayJson.parseToJsonElement(
        """{"name":"cards","sha":"$sha","image":"https://raw.githubusercontent.com/o/r/b.png","readme":true,
           "screenshots":["https://raw.githubusercontent.com/o/r/1.png","http://github.com/2.png","https://raw.githubusercontent.com/o/r/3.png"]}""",
      ).jsonObject,
    )!!
    assertEquals("https://raw.githubusercontent.com/o/r/b.png", p.image)
    assertEquals(listOf("https://raw.githubusercontent.com/o/r/1.png", "https://raw.githubusercontent.com/o/r/3.png"), p.screenshots)
    assertTrue(p.readme)
    val bare = CatalogPlugin.parse(GatewayJson.parseToJsonElement("""{"name":"x","image":"javascript:1"}""").jsonObject)!!
    assertEquals("", bare.image)
    assertEquals(false, bare.readme)
    val readme = CatalogReadme.parse(
      GatewayJson.parseToJsonElement("""{"markdown":"# Hi","url":"file:///etc","truncated":true}""").jsonObject,
    )
    assertEquals("# Hi", readme.markdown)
    assertEquals("", readme.url)
    assertTrue(readme.truncated)
  }
}
