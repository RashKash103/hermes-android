package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointsTest {
  private fun parse(text: String) = GatewayJson.parseToJsonElement(text).jsonObject

  @Test
  fun readsEndpointsWithoutEverAKey() {
    val got = parse(
      """{"endpoints":[
        {"id":"app-box","name":"box","label":"My box","base_url":"https://ai.example.org/v1","api_mode":"chat_completions",
         "models":["qwen3","llama4"],"context_length":32768,"key":{"set":true,"fingerprint":"db56-7a0d"},"editable":true},
        {"id":"my-proxy","name":"my-proxy","label":"Proxy","base_url":"https://llm.example.com/v1","api_mode":"","models":[],
         "context_length":0,"key":{"set":true},"editable":false},
        {"id":"","base_url":"https://x"},{"id":"no-url"}],"managed":false}""",
    )["endpoints"]!!.jsonArray.mapNotNull { ModelEndpoint.parse(it as JsonObject) }
    assertEquals(2, got.size)
    val box = got[0]
    assertEquals(listOf("box", "My box", "https://ai.example.org/v1", "chat_completions"), listOf(box.name, box.label, box.baseUrl, box.apiMode))
    assertEquals(listOf("qwen3", "llama4"), box.models)
    assertEquals(32768, box.contextLength)
    assertTrue(box.keySet && box.editable)
    assertEquals("db56-7a0d", box.fingerprint)
    assertFalse(got[1].editable)
    assertNull(got[1].fingerprint)
  }

  @Test
  fun aDraftBecomesTheBridgesRequest() {
    val d = EndpointDraft(name = "box", label = " My box ", url = " https://ai.example.org/v1/ ", apiMode = "anthropic_messages",
      models = "qwen3, llama4\nqwen3", context = "32768", key = " sk-box-1 ")
    val json = d.toRequest()!!.toJson()
    fun s(k: String) = json[k]!!.jsonPrimitive.content
    assertEquals(listOf("endpoint", "add", "box", "https://ai.example.org/v1", "My box", "anthropic_messages", "sk-box-1"),
      listOf(s("kind"), s("action"), s("name"), s("url"), s("label"), s("api_mode"), s("key")))
    assertEquals(listOf("qwen3", "llama4"), json["models"]!!.jsonArray.map { it.jsonPrimitive.content })
    assertEquals("32768", s("context_length"))
    assertNull(json["clear_key"])
    assertFalse(d.toRequest().toString().contains("sk-box-1"))
    // Left out, Hermes works them out.
    val bare = EndpointDraft(name = "box", url = "https://ai.example.org/v1").toRequest()!!.toJson()
    assertEquals(setOf("kind", "action", "name", "url"), bare.keys)
  }

  @Test
  fun clearingAKeyGoesOnlyWithoutANewOne() {
    assertEquals("true", EndpointDraft(name = "box", url = "https://a.example", clearKey = true).toRequest()!!.toJson()["clear_key"]!!.jsonPrimitive.content)
    assertNull(EndpointDraft(name = "box", url = "https://a.example", clearKey = true, key = "k").toRequest()!!.toJson()["clear_key"])
  }

  @Test
  fun refusesWhatTheBridgeWould() {
    val ok = EndpointDraft(name = "box", url = "https://ai.example.org/v1")
    assertNotNull(ok.toRequest())
    for (bad in listOf(
      ok.copy(url = "http://ai.example.org/v1"), ok.copy(url = "https://u:p@ai.example.org"), ok.copy(url = "https://a.example/?k=1"),
      ok.copy(url = "https://a.example/#x"), ok.copy(url = "https://"), ok.copy(url = "https://a.example/ x"),
      ok.copy(name = "Box"), ok.copy(name = "a/b"), ok.copy(name = ""), ok.copy(models = "a b, c d e!"), ok.copy(context = "10"),
      ok.copy(label = "x".repeat(49)),
    )) {
      assertNull(bad.toString(), bad.toRequest())
      assertNotNull(bad.toString(), bad.problem())
    }
    // A space between models just separates them.
    assertEquals(listOf("a", "b"), ok.copy(models = "a b").modelList)
  }

  @Test
  fun anEditStartsFromWhatHermesHas() {
    val e = ModelEndpoint("app-box", "box", "My box", "https://ai.example.org/v1", "", listOf("a", "b"), 0, true, "db56-7a0d", true)
    val d = EndpointDraft.of(e)
    assertEquals(listOf("box", "My box", "a, b", ""), listOf(d.name, d.label, d.models, d.context))
    assertEquals("", d.key)
    assertEquals(setOf("kind", "action", "name"), InstallRequest.removeEndpoint("box").toJson().keys)
  }

  @Test
  fun typedPricesGoAsPlainDollarsBothOrNeither() {
    val base = EndpointDraft(name = "box", url = "https://ai.example.org/v1")
    val json = base.copy(priceIn = "$0.60", priceOut = " 1.2 ").toRequest()!!.toJson()
    assertEquals("0.6", json["price_input"]!!.jsonPrimitive.content)
    assertEquals("1.2", json["price_output"]!!.jsonPrimitive.content)
    assertEquals("0", base.copy(priceIn = "0.00", priceOut = "0").toRequest()!!.toJson()["price_input"]!!.jsonPrimitive.content)
    assertNull(base.toRequest()!!.toJson()["price_input"])
    for ((i, o) in listOf("1" to "", "" to "1", "1.2.3" to "1", "10000" to "1", "0.00001" to "1", "." to "1")) {
      assertNull("$i/$o", base.copy(priceIn = i, priceOut = o).toRequest())
    }
    val e = ModelEndpoint.parse(
      GatewayJson.parseToJsonElement(
        """{"id":"app-box","name":"box","base_url":"https://a.example","price":{"input":"0.6","output":"1.2"},"editable":true}""",
      ).jsonObject,
    )!!
    assertEquals("0.6" to "1.2", e.price)
    assertEquals(("0.6" to "1.2"), EndpointDraft.of(e).let { it.priceIn to it.priceOut })
  }

  @Test
  fun aNameIsSuggestedFromTheHost() {
    assertEquals("ai-example", EndpointDraft.nameFor("https://ai.example.org/v1"))
    assertEquals("openrouter", EndpointDraft.nameFor("https://openrouter.ai/api/v1"))
    assertEquals("together", EndpointDraft.nameFor("https://api.together.xyz/v1"))
    assertEquals("localhost", EndpointDraft.nameFor("https://localhost:8443/v1"))
    assertEquals("", EndpointDraft.nameFor("https://"))
  }
}
