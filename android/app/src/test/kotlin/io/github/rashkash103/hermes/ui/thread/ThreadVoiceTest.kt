package io.github.rashkash103.hermes.ui.thread

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.data.ThreadRepository
import io.github.rashkash103.hermes.data.ThreadRepositoryTest.FakeGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ThreadVoiceTest {
  private val dispatcher = StandardTestDispatcher()

  @Before fun setUp() = Dispatchers.setMain(dispatcher)

  @After fun tearDown() = Dispatchers.resetMain()

  private fun json(s: String) = GatewayJson.parseToJsonElement(s)

  private fun gateway(transcribe: (FakeGateway) -> Unit) = FakeGateway().apply {
    handlers["session.create"] = {
      json("""{"session_id":"s1","messages":[],"running":false,"revision":1,"execution_generation":1,"last_sequence":0,"replay_epoch":"e1"}""")
    }
    handlers["prompt.submit"] = { json("""{"status":"queued"}""") }
    transcribe(this)
  }

  private fun TestScope.open(gw: FakeGateway): ThreadViewModel {
    val vm = ThreadViewModel(ThreadRepository(gw, backgroundScope))
    backgroundScope.launch { vm.state.collect {} }
    vm.start(null, isMain = false, folderId = null)
    return vm
  }

  @Test
  fun aVoiceNoteGoesAsItsTranscript() = runTest(dispatcher) {
    val gw = gateway { it.handlers["plugin.hermes-android.transcribe"] = { json("""{"text":" call Sam at five "}""") } }
    val vm = open(gw)
    advanceUntilIdle()
    vm.voiceNote(byteArrayOf(1, 2, 3), "m4a")
    advanceUntilIdle()
    val sent = gw.calls.single { it.first == "plugin.hermes-android.transcribe" }.second
    assertEquals("AQID", sent.string("audio_base64"))
    assertEquals("m4a", sent.string("ext"))
    assertEquals("call Sam at five", gw.calls.single { it.first == "prompt.submit" }.second.string("text"))
    assertFalse(vm.state.value.transcribing)
  }

  @Test
  fun withoutThePluginItSaysWhatIsMissing() = runTest(dispatcher) {
    val gw = gateway { it.handlers["plugin.hermes-android.transcribe"] = { throw RpcException(-32601, "method not found", null) } }
    val vm = open(gw)
    advanceUntilIdle()
    vm.voiceNote(byteArrayOf(1), "m4a")
    advanceUntilIdle()
    assertEquals("Voice notes need the hermes-android plugin on Hermes.", vm.state.value.notice)
    assertTrue(gw.calls.none { it.first == "prompt.submit" })
  }

  @Test
  fun hermesSaysWhyItCouldNotTranscribe() = runTest(dispatcher) {
    val gw = gateway { it.handlers["plugin.hermes-android.transcribe"] = { json("""{"error":"no STT provider"}""") } }
    val vm = open(gw)
    advanceUntilIdle()
    vm.voiceNote(byteArrayOf(1), "m4a")
    advanceUntilIdle()
    assertEquals("Couldn't transcribe it: no STT provider", vm.state.value.notice)
    assertTrue(gw.calls.none { it.first == "prompt.submit" })
  }
}
