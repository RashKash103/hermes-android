package io.github.rashkash103.hermes.ui.thread

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.data.ThreadRepositoryTest.FakeGateway
import io.github.rashkash103.hermes.data.TranscriptItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SubagentViewModelTest {
  private val dispatcher = StandardTestDispatcher()

  @Before fun setUp() = Dispatchers.setMain(dispatcher)

  @After fun tearDown() = Dispatchers.resetMain()

  /** A child whose rows grow as the test adds them; reads page from the cursor. */
  private class Child {
    val rows = mutableListOf("""{"role":"user","text":"Check the changelog","row_id":1,"row_kind":"message"}""")
    var running = true

    fun page(cursor: String?): kotlinx.serialization.json.JsonElement {
      val from = cursor?.toInt() ?: 0
      return GatewayJson.parseToJsonElement(
        """{"session_id":"s1","subagent_id":"sa","rows":[${rows.drop(from).joinToString(",")}],"next_cursor":"${rows.size}",
          |"reset":false,"available":true,"running":$running}""".trimMargin(),
      )
    }
  }

  private fun FakeGateway.child(child: Child) {
    handlers["session.transcript"] = { child.page(it.string("cursor")) }
  }

  private fun steers(vm: SubagentViewModel) =
    vm.state.value.transcript.items.filterIsInstance<TranscriptItem.User>().filter { it.steer }

  @Test
  fun aSteerShowsUntilTheChildReadsItAndPollingStopsWhenItFinishes() = runTest(dispatcher) {
    val gw = FakeGateway()
    val child = Child()
    gw.child(child)
    gw.handlers["subagent.steer"] = { GatewayJson.parseToJsonElement("""{"status":"queued","subagent_id":"sa","text":"be brief"}""") }
    val vm = SubagentViewModel(gw)
    backgroundScope.launch { vm.state.collect {} }
    vm.start("s1", "sa", "Check the changelog")
    runCurrent()
    assertTrue(vm.state.value.running && vm.state.value.loaded)
    assertEquals("Check the changelog", vm.state.value.goal)

    vm.steer("be brief")
    runCurrent()
    assertEquals("sa", gw.calls.last { it.first == "subagent.steer" }.second.string("subagent_id"))
    assertEquals(listOf("be brief"), steers(vm).map { it.text })
    assertTrue(steers(vm).single().pending)

    child.rows += """{"role":"user","text":"be brief","row_id":2,"row_kind":"message"}"""
    advanceTimeBy(1_600)
    runCurrent()
    assertEquals("the landed row replaces the pending one", 1, vm.state.value.transcript.items.count { (it as? TranscriptItem.User)?.text == "be brief" })
    assertEquals("1", gw.calls.last { it.first == "session.transcript" }.second.string("cursor"))

    child.running = false
    advanceTimeBy(1_600)
    runCurrent()
    assertFalse(vm.state.value.running)
    val reads = gw.calls.count { it.first == "session.transcript" }
    advanceTimeBy(10_000)
    runCurrent()
    assertEquals(reads, gw.calls.count { it.first == "session.transcript" })
  }

  @Test
  fun aRejectedSteerIsWithdrawnWithAReason() = runTest(dispatcher) {
    val gw = FakeGateway()
    val child = Child()
    gw.child(child)
    gw.handlers["subagent.steer"] = { GatewayJson.parseToJsonElement("""{"status":"rejected","subagent_id":"sa","text":"x"}""") }
    val vm = SubagentViewModel(gw)
    backgroundScope.launch { vm.state.collect {} }
    vm.start("s1", "sa", "goal")
    runCurrent()
    vm.steer("x")
    runCurrent()
    assertTrue(steers(vm).isEmpty())
    assertNotNull(vm.state.value.error)
    // Let it finish so polling ends with the test.
    child.running = false
    advanceTimeBy(1_600)
    runCurrent()
  }

  @Test
  fun stopInterruptsThatChildAndRereads() = runTest(dispatcher) {
    val gw = FakeGateway()
    val child = Child()
    gw.child(child)
    gw.handlers["subagent.interrupt"] = {
      child.running = false
      GatewayJson.parseToJsonElement("""{"found":true,"subagent_id":"sa"}""")
    }
    val vm = SubagentViewModel(gw)
    backgroundScope.launch { vm.state.collect {} }
    vm.start("s1", "sa", "goal")
    runCurrent()
    vm.stop()
    runCurrent()
    val stop = gw.calls.single { it.first == "subagent.interrupt" }.second
    assertEquals("s1", stop.string("session_id"))
    assertEquals("sa", stop.string("subagent_id"))
    assertFalse(vm.state.value.running)
  }
}
