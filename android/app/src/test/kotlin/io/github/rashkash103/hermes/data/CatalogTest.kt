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
}
