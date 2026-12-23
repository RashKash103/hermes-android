package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.ServerRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneToolsTest {
  private class Phone : Gateway {
    override val state = MutableStateFlow<ConnectionState>(ConnectionState.Connected)
    override val events = MutableSharedFlow<GatewayEvent>(extraBufferCapacity = 8)
    override val serverRequests = MutableSharedFlow<ServerRequest>(extraBufferCapacity = 8)
    override val connectedCount = MutableStateFlow(1)
    val answers = java.util.concurrent.ConcurrentHashMap<String, JsonObject>()
    val declined = java.util.concurrent.CopyOnWriteArrayList<String>()

    override suspend fun call(method: String, params: JsonObject): JsonElement = JsonObject(emptyMap())

    override fun decline(request: ServerRequest) {
      declined += request.id
    }

    override fun respond(request: ServerRequest, result: JsonObject) {
      answers[request.id] = result
    }
  }

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val gateway = Phone()
  private val mode = MutableStateFlow(DeviceMode.Ask)
  private var located = 0
  private var where: kotlinx.serialization.json.JsonObject = ToolAnswer.ok(
    kotlinx.serialization.json.buildJsonObject {
      put("latitude", kotlinx.serialization.json.JsonPrimitive(40.7))
      put("address", kotlinx.serialization.json.JsonPrimitive("1 Main St"))
    },
  )

  @After
  fun tearDown() = scope.cancel()

  private fun tools() = PhoneTools(gateway, scope, { mode.value }) { _, _ -> located++; where }

  private fun request(id: String, params: String) =
    ServerRequest(id, "plugin.request", GatewayJson.parseToJsonElement("""{"session_id":"s1",$params}""").jsonObject)

  private suspend fun until(check: () -> Boolean) = withTimeout(20_000) { while (!check()) delay(20) }

  @Test
  fun asksTheUserAndSharesOnlyAfterYes() = runBlocking {
    val tools = tools()
    delay(200)
    gateway.serverRequests.emit(request("r1", """"plugin":"hermes-android","name":"location","payload":{"why":"Coffee nearby"}"""))
    until { tools.asks.value.isNotEmpty() }
    assertEquals("Coffee nearby", tools.asks.value.single().why)
    assertEquals(0, located)
    tools.decide(tools.asks.value.single(), allow = true)
    until { gateway.answers.containsKey("r1") }
    val a = gateway.answers.getValue("r1")
    assertTrue(a["ok"]!!.jsonPrimitive.boolean)
    val v = a["value"]!!.jsonObject
    assertEquals(40.7, v["latitude"]!!.jsonPrimitive.double, 0.0)
    assertEquals("1 Main St", v["address"]!!.jsonPrimitive.content)
    assertTrue(tools.asks.value.isEmpty())
  }

  @Test
  fun noIsAnAnswerWithoutALocation() = runBlocking {
    val tools = tools()
    delay(200)
    gateway.serverRequests.emit(request("r2", """"plugin":"hermes-android","name":"location""""))
    until { tools.asks.value.isNotEmpty() }
    tools.decide(tools.asks.value.single(), allow = false)
    until { gateway.answers.containsKey("r2") }
    val a = gateway.answers.getValue("r2")
    assertFalse(a["ok"]!!.jsonPrimitive.boolean)
    assertFalse("value" in a)
    assertEquals(0, located)
  }

  @Test
  fun offRefusesAndAlwaysAnswersAtOnce() = runBlocking {
    tools()
    delay(200)
    mode.value = DeviceMode.Off
    gateway.serverRequests.emit(request("r3", """"plugin":"hermes-android","name":"location""""))
    until { gateway.answers.containsKey("r3") }
    assertFalse(gateway.answers.getValue("r3")["ok"]!!.jsonPrimitive.boolean)
    mode.value = DeviceMode.Always
    where = ToolAnswer.failed("Location is off on the phone.")
    gateway.serverRequests.emit(request("r4", """"plugin":"hermes-android","name":"location""""))
    until { gateway.answers.containsKey("r4") }
    assertEquals("Location is off on the phone.", gateway.answers.getValue("r4")["error"]!!.jsonPrimitive.content)
    assertEquals(0, located - 1)
  }

  @Test
  fun anotherPluginOrNameIsLeftAlone() = runBlocking {
    val tools = tools()
    delay(200)
    gateway.serverRequests.emit(request("r5", """"plugin":"hermes-android","name":"contacts""""))
    until { "r5" in gateway.declined }
    gateway.serverRequests.emit(request("r6", """"plugin":"someone-else","name":"location""""))
    delay(300)
    assertFalse("r6" in gateway.declined)
    assertFalse(gateway.answers.containsKey("r6"))
    assertTrue(tools.asks.value.isEmpty())
  }

  @Test
  fun countsAnAbilityRunningUntilItsAnswerIsSent() = runBlocking {
    val release = kotlinx.coroutines.CompletableDeferred<Unit>()
    val tools = PhoneTools(gateway, scope, { mode.value }) { _, _ -> release.await(); where }
    delay(200)
    gateway.serverRequests.emit(request("r9", """"plugin":"hermes-android","name":"location""""))
    until { tools.asks.value.isNotEmpty() }
    assertEquals(0, tools.running.value)
    tools.decide(tools.asks.value.single(), allow = true)
    // Hidden now, the app keeps its socket for this answer.
    assertEquals(1, tools.running.value)
    release.complete(Unit)
    until { gateway.answers.containsKey("r9") }
    until { tools.running.value == 0 }
  }
}

class PhoneAbilitiesTimesTest {
  private val zone = java.time.ZoneId.of("America/New_York")

  @Test
  fun readsTheToolsTimes() {
    assertEquals(java.time.ZonedDateTime.of(2026, 12, 24, 9, 0, 0, 0, zone).toInstant().toEpochMilli(), PhoneAbilities.instant("2026-12-24T09:00", zone))
    assertEquals(java.time.Instant.parse("2026-12-24T14:00:00Z").toEpochMilli(), PhoneAbilities.instant("2026-12-24T09:00-05:00", zone))
    assertEquals(java.time.ZonedDateTime.of(2026, 12, 24, 0, 0, 0, 0, zone).toInstant().toEpochMilli(), PhoneAbilities.instant("2026-12-24", zone))
    assertEquals(null, PhoneAbilities.instant("tomorrow", zone))
    assertEquals(java.time.LocalDate.of(2026, 12, 24), PhoneAbilities.date("2026-12-24T09:00"))
  }

  @Test
  fun measuresDistance() {
    // Two points about 1.1 km apart along a meridian.
    val d = PhoneAbilities.distanceM(37.4220, -122.0840, 37.4320, -122.0840)
    assertTrue(d in 1_100.0..1_125.0)
  }
}
