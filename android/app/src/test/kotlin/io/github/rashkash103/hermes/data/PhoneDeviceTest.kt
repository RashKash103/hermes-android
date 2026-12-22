package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.ServerRequest
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.minutes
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
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class PhoneDeviceTest {
  private class Phone : Gateway {
    override val state = MutableStateFlow<ConnectionState>(ConnectionState.Connected)
    override val events = MutableSharedFlow<GatewayEvent>(extraBufferCapacity = 8)
    override val serverRequests = MutableSharedFlow<ServerRequest>(extraBufferCapacity = 8)
    override val connectedCount = MutableStateFlow(1)
    val calls = mutableListOf<Pair<String, JsonObject>>()
    val answers = mutableMapOf<String, JsonObject>()
    val refusals = mutableMapOf<String, Int>()

    override suspend fun call(method: String, params: JsonObject): JsonElement {
      synchronized(calls) { calls += method to params }
      return JsonObject(emptyMap())
    }

    override fun decline(request: ServerRequest) {
      refusals[request.id] = 0
    }

    override fun respond(request: ServerRequest, result: JsonObject) {
      synchronized(answers) { answers[request.id] = result }
    }

    override fun refuse(request: ServerRequest, code: Int, message: String) {
      refusals[request.id] = code
    }
  }

  private val bash = File("/bin/bash")
  private lateinit var dir: File
  private lateinit var scope: CoroutineScope
  private val gateway = Phone()
  private val mode = MutableStateFlow(DeviceMode.Ask)

  @Before
  fun setUp() {
    dir = Files.createTempDirectory("phone").toFile()
    scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  }

  @After
  fun tearDown() {
    scope.cancel()
    dir.deleteRecursively()
  }

  private fun device() = PhoneDevice(
    gateway, scope, mode, { "android-test1234" },
    PhoneShell(bash, File(dir, "home"), File(dir, "tmp")),
    PhoneFacts("Android 16 (API 36), Pixel 7", "aarch64", "Pixel 7", "0.1.19"),
  )

  private fun request(id: String, method: String, params: String) =
    ServerRequest(id, method, GatewayJson.parseToJsonElement("""{"device_id":"android-test1234","session_id":"s1",$params}""").jsonObject)

  private suspend fun until(what: String, check: () -> Boolean) = withTimeout(20_000) {
    while (!check()) delay(20)
  }

  @Test
  fun declaresThePhoneAndWithdrawsItWhenTurnedOff() = runBlocking {
    device()
    until("declared") { synchronized(gateway.calls) { gateway.calls.isNotEmpty() } }
    val declared = synchronized(gateway.calls) { gateway.calls.last() }
    assertEquals("client.capabilities", declared.first)
    val d = declared.second["device"]!!.jsonObject
    assertEquals("ask", d["mode"]!!.jsonPrimitive.content)
    assertEquals("linux", d["os"]!!.jsonPrimitive.content)
    assertEquals(File(dir, "home").path, d["home"]!!.jsonPrimitive.content)
    mode.value = DeviceMode.Off
    until("withdrawn") { synchronized(gateway.calls) { gateway.calls.last().second["device"]!!.jsonObject.size == 2 } }
    assertEquals("off", synchronized(gateway.calls) { gateway.calls.last() }.second["device"]!!.jsonObject["mode"]!!.jsonPrimitive.content)
  }

  @Test
  fun runsOnlyWithAGrantItMinted() = runBlocking {
    assumeTrue(bash.canExecute())
    val device = device()
    delay(200)
    gateway.serverRequests.emit(request("x1", "device.exec", """"exec_id":"e1","grant":"made-up","command":"echo hi""""))
    until("refused") { "x1" in gateway.refusals }
    assertEquals(PhoneDevice.NO_GRANT, gateway.refusals["x1"])

    gateway.serverRequests.emit(request("a1", "device.authorize", """"tool":"terminal","summary":"Run a command: echo","detail":"echo hi""""))
    until("asked") { device.asks.value.isNotEmpty() }
    assertEquals("echo hi", device.asks.value.single().detail)
    device.decide(device.asks.value.single(), DeviceDecision.Once)
    val grant = gateway.answers["a1"]!!
    assertEquals("once", grant["scope"]!!.jsonPrimitive.content)
    val g = grant["grant"]!!.jsonPrimitive.content

    gateway.serverRequests.emit(request("x2", "device.exec", """"exec_id":"e2","grant":"$g","command":"read l; echo \"${'$'}l from ${'$'}HOME\"; exit 3","stdin":"hello\n""""))
    until("ran") { synchronized(gateway.answers) { "x2" in gateway.answers } }
    val out = synchronized(gateway.answers) { gateway.answers["x2"]!! }
    assertEquals("hello from ${File(dir, "home").path}", out["output"]!!.jsonPrimitive.content.trim())
    assertEquals(3, out["exit_code"]!!.jsonPrimitive.int)

    gateway.serverRequests.emit(request("r1", "device.release", """"grant":"$g""""))
    until("released") { synchronized(gateway.answers) { "r1" in gateway.answers } }
    assertTrue(gateway.answers["r1"]!!["released"]!!.jsonPrimitive.boolean)
    gateway.serverRequests.emit(request("x3", "device.exec", """"exec_id":"e3","grant":"$g","command":"echo again""""))
    until("refused after release") { "x3" in gateway.refusals }
  }

  @Test
  fun anotherDeviceOrOffIsRefused() = runBlocking {
    device()
    delay(200)
    gateway.serverRequests.emit(ServerRequest("a1", "device.authorize", GatewayJson.parseToJsonElement("""{"device_id":"someone-else1","tool":"terminal"}""").jsonObject))
    until("refused") { "a1" in gateway.refusals }
    assertEquals(PhoneDevice.NOT_THIS_DEVICE, gateway.refusals["a1"])
    mode.value = DeviceMode.Off
    delay(200)
    gateway.serverRequests.emit(request("a2", "device.authorize", """"tool":"terminal""""))
    until("refused off") { "a2" in gateway.refusals }
  }

  @Test
  fun alwaysGrantsForTheChatWithoutAsking() = runBlocking {
    mode.value = DeviceMode.Always
    val device = device()
    delay(200)
    gateway.serverRequests.emit(request("a1", "device.authorize", """"tool":"terminal","summary":"Run""""))
    until("granted") { synchronized(gateway.answers) { "a1" in gateway.answers } }
    assertEquals("session", gateway.answers["a1"]!!["scope"]!!.jsonPrimitive.content)
    assertTrue(device.asks.value.isEmpty())
  }

  @Test
  fun aTimeoutStopsTheScript() = runBlocking {
    assumeTrue(bash.canExecute())
    val res = PhoneShell(bash, File(dir, "home"), File(dir, "tmp")).run("e1", "echo started; while :; do :; done", null, null, false, 1)
    assertEquals(124, res.exitCode)
    assertTrue(res.output, res.output.startsWith("started"))
  }

  @Test
  fun grantsAreForTheirChatAndExpire() {
    var now = 0L
    val book = GrantBook { now }
    val g = book.mint("s1", 30.minutes)
    assertTrue(book.holds(g, "s1"))
    assertFalse(book.holds(g, "s2"))
    now += 31.minutes.inWholeMilliseconds
    assertFalse(book.holds(g, "s1"))
  }

  @Test
  fun theOutputKeepsItsTail() {
    val tail = TailBuffer(4)
    "abcdefghij".toByteArray().let { tail.write(it, 0, it.size) }
    assertEquals("ghij", tail.text())
    assertTrue(tail.dropped)
  }
}
