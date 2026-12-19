package io.github.rashkash103.hermes.ui.thread

import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.data.Outbox
import io.github.rashkash103.hermes.data.ThreadRepository
import io.github.rashkash103.hermes.data.ThreadRepositoryTest.FakeGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ThreadOutboxTest {
  private val dispatcher = StandardTestDispatcher()

  @Before fun setUp() = Dispatchers.setMain(dispatcher)

  @After fun tearDown() = Dispatchers.resetMain()

  @Test
  fun offlineAMessageGoesToTheOutboxAndShowsInTheThread() = runTest(dispatcher) {
    val gw = FakeGateway().apply {
      handlers["session.create"] = {
        GatewayJson.parseToJsonElement("""{"session_id":"s1","messages":[],"running":false,"revision":1,"execution_generation":1,"last_sequence":0,"replay_epoch":"e1"}""")
      }
    }
    val box = Outbox(null)
    val vm = ThreadViewModel(ThreadRepository(gw, backgroundScope), outbox = box)
    backgroundScope.launch { vm.state.collect {} }
    vm.start(null, isMain = false, folderId = null)
    advanceUntilIdle()
    gw.state.value = ConnectionState.Waiting(kotlin.time.Duration.parse("5s"), "offline")
    advanceUntilIdle()
    assertTrue(vm.state.value.canQueue)

    vm.send("  Book the 9:40  ")
    advanceUntilIdle()
    assertEquals(listOf("s1" to "Book the 9:40"), box.items.value.map { it.sessionId to it.text })
    assertEquals(1, vm.state.value.outbox.size)
    assertTrue(gw.calls.none { it.first == "prompt.submit" })

    // Commands can't wait: they need Hermes to answer.
    vm.send("/status")
    advanceUntilIdle()
    assertEquals(1, box.items.value.size)
    assertNotNull(vm.state.value.notice)
  }
}
