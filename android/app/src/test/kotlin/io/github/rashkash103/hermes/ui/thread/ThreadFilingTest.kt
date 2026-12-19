package io.github.rashkash103.hermes.ui.thread

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.obj
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.data.Folder
import io.github.rashkash103.hermes.data.FolderRepository
import io.github.rashkash103.hermes.data.SettingsStore
import io.github.rashkash103.hermes.data.ThreadRepository
import io.github.rashkash103.hermes.data.ThreadRepositoryTest.FakeGateway
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ThreadFilingTest {
  private val dispatcher = StandardTestDispatcher()
  private val dir = Files.createTempDirectory("filing").toFile()
  private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private var files = 0

  /** Lets the settings store's disk reads, which run on real threads, land before checking. */
  private fun TestScope.settle() = repeat(40) {
    advanceUntilIdle()
    Thread.sleep(10)
  }

  @Before fun setUp() = Dispatchers.setMain(dispatcher)

  @After
  fun tearDown() {
    Dispatchers.resetMain()
    io.cancel()
    dir.deleteRecursively()
  }

  private fun json(s: String) = GatewayJson.parseToJsonElement(s)

  private fun gateway(answer: String = "Garden.") = FakeGateway().apply {
    handlers["session.create"] = {
      json("""{"session_id":"s1","messages":[],"running":false,"revision":1,"execution_generation":1,"last_sequence":0,"replay_epoch":"e1"}""")
    }
    handlers["prompt.submit"] = { json("""{"status":"queued"}""") }
    handlers["projects.tree"] = {
      json("""{"projects":[{"id":"p_w","label":"Work","sessionCount":0},{"id":"p_g","label":"Garden","color":"#1E9E75","sessionCount":0}]}""")
    }
    handlers["llm.oneshot"] = { json("""{"text":"$answer"}""") }
    handlers["session.mutate"] = { p -> json("""{"applied":true,"revision":${(p["expected_revision"]?.jsonPrimitive?.int ?: 1) + 1}}""") }
  }

  private fun TestScope.viewModel(gw: FakeGateway, autoFile: Boolean = true): ThreadViewModel {
    val settings = SettingsStore(PreferenceDataStoreFactory.create(scope = io) { dir.resolve("${'$'}{files++}.preferences_pb") })
    if (!autoFile) runBlocking { settings.setAutoFile(false) }
    val vm = ThreadViewModel(ThreadRepository(gw, backgroundScope), FolderRepository(gw), settings)
    backgroundScope.launch { vm.state.collect {} }
    return vm
  }

  private fun FakeGateway.membership(): List<String?> = calls.filter { it.first == "session.mutate" }.map {
    val m = it.second.obj("payload")?.obj("project_membership")
    m?.string("project_id") ?: m?.string("state")
  }

  @Test
  fun aNewThreadIsFiledWhereHermesSaysAndCanBeUndone() = runTest(dispatcher) {
    val gw = gateway()
    val vm = viewModel(gw)
    vm.start(null, isMain = false)
    settle()
    vm.send("When should I plant tomatoes?")
    settle()

    val ask = gw.calls.single { it.first == "llm.oneshot" }.second
    assertEquals("s1", ask.string("session_id"))
    assertEquals("When should I plant tomatoes?", ask.string("input"))
    assertEquals(FolderRepository.SUGGEST_TOKENS, ask["max_tokens"]?.jsonPrimitive?.int)
    assertTrue(ask.string("instructions")!!.contains("Work\nGarden"))
    assertEquals(listOf<String?>("p_g"), gw.membership())
    assertEquals(Folder("p_g", "Garden", "#1E9E75", 0), vm.state.value.filed)

    vm.undoFiling()
    settle()
    assertEquals(listOf("p_g", "detached"), gw.membership())
    assertNull(vm.state.value.filed)

    // Only the first message files a thread.
    vm.send("And peppers?")
    settle()
    assertEquals(1, gw.calls.count { it.first == "llm.oneshot" })
  }

  @Test
  fun noFolderFitsSoItStaysPut() = runTest(dispatcher) {
    val gw = gateway(answer = "none")
    val vm = viewModel(gw)
    vm.start(null, isMain = false)
    settle()
    vm.send("What's 2+2?")
    settle()
    assertEquals(1, gw.calls.count { it.first == "llm.oneshot" })
    assertEquals(emptyList<String?>(), gw.membership())
    assertNull(vm.state.value.filed)
  }

  @Test
  fun offInSettingsOrStartedInAFolderOrAnOldThreadAsksNothing() = runTest(dispatcher) {
    val off = gateway()
    viewModel(off, autoFile = false).apply {
      settle()
      start(null, isMain = false)
      settle()
      send("When should I plant tomatoes?")
      settle()
    }
    assertEquals(0, off.calls.count { it.first == "llm.oneshot" })

    val inFolder = gateway()
    viewModel(inFolder).apply {
      start(null, isMain = false, folderId = "p_w")
      settle()
      send("Quarterly plan")
      settle()
    }
    assertEquals(0, inFolder.calls.count { it.first == "llm.oneshot" })

    val existing = gateway()
    existing.handlers["session.resume"] = existing.handlers.getValue("session.create")
    viewModel(existing).apply {
      start("s1", isMain = false)
      settle()
      send("Another question")
      settle()
    }
    assertEquals(0, existing.calls.count { it.first == "llm.oneshot" })
  }

  private class Runs : io.github.rashkash103.hermes.push.RunBoard {
    val log = mutableListOf<String>()
    override fun working(sessionId: String, title: String?, since: Long, note: String?) { log += "working $sessionId" }
    override fun notWorking(sessionId: String) { log += "idle $sessionId" }
  }

  @Test
  fun leavingAThreadWhileHermesWorksPostsARunNotification() = runTest(dispatcher) {
    val gw = gateway().apply {
      handlers["session.create"] = {
        json("""{"session_id":"s1","messages":[],"running":true,"revision":1,"execution_generation":1,"last_sequence":0,"replay_epoch":"e1"}""")
      }
    }
    val runs = Runs()
    val settings = SettingsStore(PreferenceDataStoreFactory.create(scope = io) { dir.resolve("${'$'}{files++}.preferences_pb") })
    val vm = ThreadViewModel(ThreadRepository(gw, backgroundScope), FolderRepository(gw), settings, runs = runs)
    backgroundScope.launch { vm.state.collect {} }
    vm.start(null, isMain = false)
    settle()
    // Not yet on screen: nothing, even though it's running.
    assertTrue(runs.log.none { it.startsWith("working") })
    vm.setOnScreen(true)
    settle()
    vm.setOnScreen(false)
    settle()
    assertEquals("working s1", runs.log.last())
    vm.setOnScreen(true)
    settle()
    assertEquals("idle s1", runs.log.last())
  }
}
