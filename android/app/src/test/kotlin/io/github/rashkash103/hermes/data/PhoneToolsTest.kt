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
  private var where: Located = Located.Found(Fix(40.7, -74.0, 12, 3, "1 Main St"))

  @After
  fun tearDown() = scope.cancel()

  private fun tools() = PhoneTools(gateway, scope, mode) { located++; where }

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
    tools.decide(tools.asks.value.single(), share = true)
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
    tools.decide(tools.asks.value.single(), share = false)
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
    where = Located.Failed("Location is off on the phone.")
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
}
