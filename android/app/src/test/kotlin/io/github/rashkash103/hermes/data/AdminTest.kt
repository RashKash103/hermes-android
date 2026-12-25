package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.ui.artifacts.Dashboard
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdminTest {
  private val usageJson = """{"days":7,
    "totals":{"input_tokens":47000,"output_tokens":26000,"cache_read_tokens":2500000,"reasoning_tokens":3600,"estimated_cost":4.55,"actual_cost":0,"sessions":41,"api_calls":151},
    "daily":[{"day":"2026-12-19","estimated_cost":0.05,"input_tokens":9000,"output_tokens":100,"cache_read_tokens":0,"reasoning_tokens":0,"sessions":1,"api_calls":2},
             {"day":"2026-12-20","estimated_cost":1.0,"input_tokens":1,"output_tokens":1,"sessions":4,"api_calls":34},{"day":"bad"}],
    "models":[{"model":"claude-opus-5-5","input_tokens":49000,"output_tokens":27000,"estimated_cost":4.83,"sessions":40,"api_calls":165}],
    "tasks":[{"task":"background_review","estimated_cost":0.19,"api_calls":6,"models":["claude-opus-5-5"]}],
    "skills":[{"skill":"release-tracker","loads":1,"edits":0}],"tools":[{"tool":"terminal","calls":92},{"tool":"web_search","calls":33}]}"""

  @Test
  fun usageReadsAndDrawsAsADashboard() {
    val u = HermesUsage.parse(GatewayJson.parseToJsonElement(usageJson).jsonObject)!!
    assertEquals(2, u.daily.size)
    assertEquals(41, u.totals.sessions)
    val d = u.toDashboard(LocalDate.parse("2026-12-20"))
    val stats = d.sections.first() as Dashboard.Stats
    assertEquals("$4.55", stats.items.first { it.label == "Spend" }.value)
    assertEquals("$1.00", stats.items.first { it.label == "Peak" }.value)
    val chart = d.sections.filterIsInstance<Dashboard.Chart>().single()
    assertEquals(7, chart.x.size)
    assertEquals(listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.05, 1.0), chart.series.single().values)
    val bars = d.sections.filterIsInstance<Dashboard.Progress>()
    assertEquals(listOf(null, "Cost by model", "Background tasks", "Skills", "Tools"), bars.map { it.title })
    assertEquals("Background review", bars[2].items.single().label)
    assertEquals(92.0 / 125, bars[4].items.first().value, 1e-9)
  }

  @Test
  fun insightsBucketThreadsInThePhonesTimeZone() {
    // Three threads: Fri 18 Dec 23:30 UTC (Sat 00:30 in Berlin), Sat 19 and Sun 20 Dec at 09:00 UTC.
    val fri = java.time.ZonedDateTime.parse("2026-12-18T23:30:00Z").toEpochSecond().toDouble()
    val sat = java.time.ZonedDateTime.parse("2026-12-19T09:00:00Z").toEpochSecond().toDouble()
    val sun = java.time.ZonedDateTime.parse("2026-12-20T09:00:00Z").toEpochSecond().toDouble()
    val json = usageJson.trimEnd('}') + ""","insights":{"overview":{"total_sessions":3,"total_messages":12,"user_messages":6,"assistant_messages":6,
      "total_tool_calls":4,"total_hours":1.5,"avg_session_duration":1800,"avg_messages_per_session":4,"unknown_cost_sessions":1},
      "models_without_pricing":["deepseek-chat"],
      "platforms":[{"platform":"gui","sessions":2,"messages":8},{"platform":"matrix","sessions":1,"messages":4}],
      "top":[{"label":"Most messages","value":"6 msgs","date":"Dec 19"}],"starts":[$sun,$sat,$fri]}}"""
    val u = HermesUsage.parse(GatewayJson.parseToJsonElement(json).jsonObject)!!
    val berlin = u.toDashboard(LocalDate.parse("2026-12-20"), java.time.ZoneId.of("Europe/Berlin")).sections
    val weekday = berlin.filterIsInstance<Dashboard.Chart>().first { it.title == "By weekday" }.series.single().values
    // Monday first: Saturday holds two (Friday's late thread is Saturday there), Sunday one.
    assertEquals(listOf(0.0, 0.0, 0.0, 0.0, 0.0, 2.0, 1.0), weekday)
    val habits = berlin.filterIsInstance<Dashboard.Stats>().first { it.title == "Habits" }.items
    assertEquals("2 of 7", habits.first { it.label == "Active days" }.value)
    assertEquals("2 days", habits.first { it.label == "Longest streak" }.value)
    val utc = u.toDashboard(LocalDate.parse("2026-12-20"), java.time.ZoneOffset.UTC).sections
    assertEquals("3 days", utc.filterIsInstance<Dashboard.Stats>().first { it.title == "Habits" }.items.first { it.label == "Longest streak" }.value)
    val talk = berlin.filterIsInstance<Dashboard.Stats>().first { it.title == "Conversations" }.items
    assertEquals("1 h 30 min", talk.first { it.label == "Time together" }.value)
    assertEquals("30 min", talk.first { it.label == "Per thread" }.value)
    assertEquals(listOf("Apps", "Matrix"), berlin.filterIsInstance<Dashboard.Progress>().first { it.title == "Where you talk to Hermes" }.items.map { it.label })
    assertTrue(berlin.filterIsInstance<Dashboard.Callout>().single().text.contains("deepseek-chat"))
    // An older plugin sends no insights: the page is as before.
    assertNull(HermesUsage.parse(GatewayJson.parseToJsonElement(usageJson).jsonObject)!!.insights)
  }

  @Test
  fun amountsReadShort() {
    assertEquals("$0", HermesUsage.money(0.0))
    assertEquals("<$0.01", HermesUsage.money(0.004))
    assertEquals("2.5M", HermesUsage.count(2_500_000.0))
    assertEquals("47K", HermesUsage.count(47_000.0))
    assertEquals("3.6K", HermesUsage.count(3600.0))
  }

  @Test
  fun learningKeepsOnlyEdgesBetweenItsNodes() {
    val l = Learning.parse(
      GatewayJson.parseToJsonElement(
        """{"nodes":[{"id":"a","label":"release-tracker","kind":"skill","use_count":14},{"id":"m","kind":"memory","source":"user"},{"label":"no id"}],
           "edges":[{"source":"a","target":"m"},{"source":"a","target":"gone"}]}""",
      ).jsonObject,
    )
    assertEquals(listOf("a", "m"), l.nodes.map { it.id })
    assertTrue(l.nodes[1].memory)
    assertEquals(listOf("a" to "m"), l.edges)
  }

  @Test
  fun memoryStatusWithoutACurator() {
    val s = MemoryStatus.parse(GatewayJson.parseToJsonElement("""{"files":{"memory":2048,"user":0},"provider":"","curator":null}""").jsonObject)
    assertEquals(2048L, s.memoryBytes)
    assertNull(s.curator)
  }

  @Test
  fun approvalRulesAreReadAndAnOlderPluginHasNone() = runTest {
    val g = ThreadRepositoryTest.FakeGateway().apply {
      handlers["plugin.hermes-android.approval_rules"] = {
        GatewayJson.parseToJsonElement("""{"mode":"smart","rules":[{"rule":"mcp_gmail_*","verb":"ask"}],"error":null}""")
      }
    }
    val r = AdminRepository(g).approvalRules()!!
    assertEquals(listOf(ApprovalRules.Rule("mcp_gmail_*", "ask")), r.rules)
    assertNull(r.error)
    assertTrue(ApprovalRules.mode(r.mode)!!.startsWith("A reviewer model"))
    g.handlers["plugin.hermes-android.approval_rules"] = { throw RpcException(-32601, "no such method", null) }
    assertNull(AdminRepository(g).approvalRules())
  }

  @Test
  fun pluginsWithOneNameKeepTheirKeys() = runTest {
    val g = ThreadRepositoryTest.FakeGateway().apply {
      handlers["plugins.manage"] = {
        GatewayJson.parseToJsonElement(
          """{"plugins":[{"name":"deepinfra","key":"model-providers/deepinfra","status":"enabled"},""" +
            """{"name":"deepinfra","key":"image-gen/deepinfra","status":"disabled"},{"name":"x","status":"enabled"},""" +
            """{"name":"x","status":"enabled"}]}""",
        )
      }
    }
    val list = AdminRepository(g).plugins()
    // Each key once (the screen's list needs unique keys), and a plugin without one goes by its name.
    assertEquals(listOf("model-providers/deepinfra", "x", "image-gen/deepinfra"), list.map { it.key })
  }

  @Test
  fun aPluginErrorIsAnError() = runTest {
    val g = ThreadRepositoryTest.FakeGateway().apply {
      handlers["plugin.hermes-android.usage"] = { GatewayJson.parseToJsonElement("""{"error":"Hermes' session store can't be read right now"}""") }
      handlers["plugins.manage"] = {
        GatewayJson.parseToJsonElement("""{"plugins":[{"name":"z","status":"enabled"},{"name":"a","status":"disabled"},{"name":"b","status":"enabled"}]}""")
      }
      handlers["mcp.servers.list"] = { GatewayJson.parseToJsonElement("""{"servers":[{"name":"github","transport":"http","url":"https://x","enabled":true}]}""") }
      handlers["mcp.servers.status"] = { GatewayJson.parseToJsonElement("""{"servers":[{"name":"github","status":"connected","tools":41,"needs_auth":false}]}""") }
    }
    val repo = AdminRepository(g)
    val e = runCatching { repo.usage(30) }.exceptionOrNull()
    assertTrue(e is RpcException && e.message == "Hermes' session store can't be read right now")
    assertEquals(listOf("b", "z", "a"), repo.plugins().map { it.name })
    val m = repo.mcpServers().single()
    assertEquals(41, m.tools)
    assertFalse(m.needsAuth)
  }
}
