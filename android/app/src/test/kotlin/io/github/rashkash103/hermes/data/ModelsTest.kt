package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.long
import io.github.rashkash103.hermes.core.rpc.obj
import io.github.rashkash103.hermes.core.rpc.string
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ModelsTest {
  private fun json(s: String) = GatewayJson.parseToJsonElement(s).jsonObject

  // Shaped like model.options in gateway/session_config.py, as the fake gateway serves it.
  private val options = json(
    """{"model":"m1","provider":"a","providers":[
      {"slug":"a","name":"Alpha","models":["m1","m2","gone"],"unavailable_models":["gone"],"authenticated":true,
       "capabilities":{"m2":{"reasoning":true,"reasoning_efforts":["low","high"]}},
       "pricing":{"m1":{"input":"$1","output":"$2","free":false},"m2":{"free":true}},"warning":"Near the limit"},
      {"slug":"b","name":"Beta","models":["x/m3"],"authenticated":true},
      {"slug":"c","name":"Signed out","models":["m4"],"authenticated":false},
      {"slug":"d","name":"Empty","models":[]}]}""",
  )

  @Test
  fun parsesOptions() {
    val o = ModelOptions.parse(options)
    assertEquals(ModelRoute("m1", "a"), o.current)
    assertEquals(listOf("a", "b"), o.providers.map { it.slug })
    assertEquals(listOf("m1", "m2"), o.providers[0].models.map { it.id })
    assertEquals("Near the limit", o.providers[0].warning)
    assertEquals("$1 in · $2 out", o.find("m1", "a")?.price)
    assertEquals("Free", o.find("m2", "a")?.price)
    assertEquals(listOf("low", "high"), o.find("m2", "a")?.efforts)
    assertTrue(o.find("m2", "a")!!.reasoning)
    assertEquals(3, o.count)
    assertTrue(o.hasChoice)
  }

  @Test
  fun endpointPricesFillOnlyWhatHermesLeftUnpriced() {
    val prices = ModelOptions.parsePrices(
      json(
        """{"prices":{"a":{"m1":{"input":"$9","output":"$9"},"m2":{"input":"$9"}},
          "b":{"x/m3":{"input":"$0.60","output":"$1.20","cache":"$0.10","free":false},"other":{"free":true}},
          "z":{"junk":{"input":""}}}}""",
      ),
    )
    assertEquals(setOf("a", "b"), prices.byModel.keys)
    val o = ModelOptions.parse(options).withPrices(prices)
    // Hermes' own prices stay.
    assertEquals("$1 in · $2 out", o.find("m1", "a")?.price)
    assertEquals("Free", o.find("m2", "a")?.price)
    assertEquals("$0.60 in · $1.20 out", o.find("x/m3", "b")?.price)
    assertEquals(o, o.withPrices(EndpointPrices()))
  }

  @Test
  fun aTypedPriceCoversTheRestOfAnEndpointsModels() {
    val prices = ModelOptions.parsePrices(
      json(
        """{"prices":{"b":{"other":{"input":"$5","output":"$6"}}},
          "defaults":{"b":{"input":"$0.50","output":"$1.50","cache":null,"free":false},"a":{"input":"free","output":"free","free":true}}}""",
      ),
    )
    assertEquals(mapOf("b" to "$0.50 in · $1.50 out", "a" to "Free"), prices.typed)
    val o = ModelOptions.parse(options).withPrices(prices)
    assertEquals("$0.50 in · $1.50 out", o.find("x/m3", "b")?.price)
    // Hermes' own still win.
    assertEquals("$1 in · $2 out", o.find("m1", "a")?.price)
  }

  @Test
  fun oneModelIsNoChoice() {
    val o = ModelOptions.parse(json("""{"model":"m1","provider":"a","providers":[{"slug":"a","name":"A","models":["m1"]}]}"""))
    assertFalse(o.hasChoice)
  }

  @Test
  fun sessionInfoRepaintsModelAndFences() {
    val t = TranscriptReducer.fromSnapshot(
      json("""{"session_id":"s1","messages":[],"revision":3,"execution_generation":2,"info":{"model":"m1","provider":"a","title":"T"}}"""),
    )
    assertEquals(ModelRoute("m1", "a"), t.model)
    val e = GatewayEvent(
      "session.info", "s1",
      json("""{"model":"m2","provider":"a","reasoning_effort":"high","revision":4,"execution_generation":2,"title":""}"""),
      seq = 5, replayEpoch = null, executionGeneration = null,
    )
    val next = TranscriptReducer.apply(t, e)
    assertEquals(ModelRoute("m2", "a", "high"), next.model)
    assertEquals(4, next.revision)
    assertEquals("T", next.title)
  }

  private fun repoWithThread(gw: ThreadRepositoryTest.FakeGateway, scope: kotlinx.coroutines.CoroutineScope): ThreadRepository {
    gw.handlers["session.resume"] = {
      json("""{"session_id":"s1","messages":[],"revision":7,"execution_generation":2,"info":{"model":"m1","provider":"a","source":"gui"}}""")
    }
    return ThreadRepository(gw, scope).also { it.open("s1") }
  }

  @Test
  fun switchSendsFencesAndConfirmsWithToken() = runTest(UnconfinedTestDispatcher()) {
    val gw = ThreadRepositoryTest.FakeGateway()
    val r = repoWithThread(gw, backgroundScope)
    runCurrent()
    gw.handlers["session.mutate"] = { p ->
      val payload = p.obj("payload")!!
      if (payload.string("confirm") == null) {
        json("""{"status":"confirmation_required","confirm_required":true,"confirm":"tok","target_model":"m2","target_provider":"a",
          "confirm_message":"Costs more","warnings":[{"kind":"cost","title":"Expensive","message":"30x"}]}""")
      } else {
        json("""{"session_id":"s1","operation":"model","revision":8,"model":"m2","provider":"a"}""")
      }
    }
    val first = r.switchModel("m2", "a")
    assertEquals(ModelSwitch.NeedsConfirmation("m2", "a", "Costs more", listOf("Expensive" to "30x"), "tok"), first)
    val sent = gw.calls.last { it.first == "session.mutate" }.second
    assertEquals(7L, sent.long("expected_revision"))
    assertEquals(2L, sent.long("expected_generation"))
    assertEquals("model", sent.string("operation"))
    assertEquals(ModelRoute("m1", "a"), r.transcript.value?.model)

    assertEquals(ModelSwitch.Applied, r.switchModel("m2", "a", confirm = "tok"))
    assertEquals("tok", gw.calls.last().second.obj("payload")?.string("confirm"))
    assertEquals(ModelRoute("m2", "a"), r.transcript.value?.model)
    assertEquals(8L, r.transcript.value?.revision)
  }

  @Test
  fun staleFencesRetryOnceWithTheFreshOnes() = runTest(UnconfinedTestDispatcher()) {
    val gw = ThreadRepositoryTest.FakeGateway()
    val r = repoWithThread(gw, backgroundScope)
    runCurrent()
    var n = 0
    gw.handlers["session.mutate"] = { p ->
      n++
      if (p.long("expected_revision") != 9L) {
        throw RpcException(4009, "revision_conflict", buildJsonObject {
          put("reason", "revision_conflict")
          put("revision", 9)
          put("execution_generation", 2)
        })
      }
      json("""{"session_id":"s1","operation":"model","revision":10,"model":"m2","provider":"a"}""")
    }
    assertEquals(ModelSwitch.Applied, r.switchModel("m2", "a"))
    assertEquals(2, n)
    val ids = gw.calls.filter { it.first == "session.mutate" }.map { it.second.string("request_id") }
    assertEquals("a retry reuses the request id", 1, ids.toSet().size)
  }

  @Test
  fun busyAndUnknownModelsSayWhy() = runTest(UnconfinedTestDispatcher()) {
    val gw = ThreadRepositoryTest.FakeGateway()
    val r = repoWithThread(gw, backgroundScope)
    runCurrent()
    gw.handlers["session.mutate"] = { throw RpcException(4009, "busy", buildJsonObject { put("reason", "session_busy") }) }
    assertEquals(ModelSwitch.Failed("Wait for Hermes to finish first."), r.switchModel("m2", "a"))
    gw.handlers["session.mutate"] = { throw RpcException(4001, "no", buildJsonObject { put("reason", "model_resolution_failed") }) }
    assertEquals(ModelSwitch.Failed("Hermes couldn't find that model."), r.switchModel("zz", ""))
    assertNull("an empty provider is left out", gw.calls.last().second.obj("payload")?.get("provider"))
  }

  @Test
  fun effortSendsNullForDefault() = runTest(UnconfinedTestDispatcher()) {
    val gw = ThreadRepositoryTest.FakeGateway()
    val r = repoWithThread(gw, backgroundScope)
    runCurrent()
    gw.handlers["session.mutate"] = { json("""{"applied":true}""") }
    assertNull(r.setReasoningEffort("high"))
    assertEquals("high", r.transcript.value?.model?.reasoningEffort)
    assertNull(r.setReasoningEffort(null))
    assertEquals(JsonNull, gw.calls.last().second.obj("payload")?.get("effort"))
    assertEquals("", r.transcript.value?.model?.reasoningEffort)
  }

  @Test
  fun optionsAskForExplicitProvidersOnly() = runTest(UnconfinedTestDispatcher()) {
    val gw = ThreadRepositoryTest.FakeGateway()
    val r = repoWithThread(gw, backgroundScope)
    runCurrent()
    gw.handlers["model.options"] = { options }
    assertEquals(3, r.modelOptions()?.count)
    val sent: JsonObject = gw.calls.last().second
    assertEquals("s1", sent.string("session_id"))
    assertEquals("true", sent["explicit_only"].toString())
  }
}
