package io.github.rashkash103.hermes.ui.thread

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.data.Attachment
import io.github.rashkash103.hermes.data.FileReader
import io.github.rashkash103.hermes.data.PickedFile
import io.github.rashkash103.hermes.data.ThreadRepository
import io.github.rashkash103.hermes.data.ThreadRepositoryTest.FakeGateway
import io.github.rashkash103.hermes.data.TranscriptItem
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ThreadAttachmentsTest {
  private val dispatcher = StandardTestDispatcher()

  @Before fun setUp() = Dispatchers.setMain(dispatcher)

  @After fun tearDown() = Dispatchers.resetMain()

  private fun json(s: String) = GatewayJson.parseToJsonElement(s)

  private val reader = FileReader { uri ->
    when (uri) {
      "content://photo" -> PickedFile("ticket.jpg", "image/jpeg", byteArrayOf(1, 2, 3))
      "content://doc" -> PickedFile("trip.ics", "text/calendar", "BEGIN".toByteArray())
      else -> throw java.io.FileNotFoundException(uri)
    }
  }

  private fun gateway() = FakeGateway().apply {
    handlers["session.create"] = {
      json("""{"session_id":"s1","messages":[],"running":false,"revision":1,"execution_generation":1,"last_sequence":0,"replay_epoch":"e1"}""")
    }
    handlers["prompt.submit"] = { json("""{"status":"streaming"}""") }
    handlers["image.attach_bytes"] = {
      json("""{"attached":true,"path":"/h/upload_1.jpg","count":1,"text":"[User attached image: upload_1.jpg]"}""")
    }
    handlers["file.attach"] = { json("""{"attached":true,"name":"trip.ics","ref_text":"@file:uploads/trip.ics"}""") }
    handlers["image.detach"] = { json("""{"detached":true,"count":0}""") }
  }

  private fun TestScope.viewModel(gw: FakeGateway): ThreadViewModel {
    val vm = ThreadViewModel(ThreadRepository(gw, backgroundScope), files = reader)
    backgroundScope.launch { vm.state.collect {} }
    vm.start(null, isMain = false, folderId = null)
    return vm
  }

  @Test
  fun aPhotoAndAFileGoWithTheMessage() = runTest(dispatcher) {
    val gw = gateway()
    val vm = viewModel(gw)
    advanceUntilIdle()
    vm.attach(listOf("content://photo", "content://doc"))
    advanceUntilIdle()
    val ready = vm.state.value.attachments
    assertEquals(listOf(Attachment.State.Ready, Attachment.State.Ready), ready.map { it.state })
    val photo = gw.calls.single { it.first == "image.attach_bytes" }.second
    assertEquals("AQID", photo.string("content_base64"))
    assertEquals("ticket.jpg", photo.string("filename"))
    assertEquals("data:text/calendar;base64,QkVHSU4=", gw.calls.single { it.first == "file.attach" }.second.string("data_url"))

    vm.send("Add this to my calendar")
    advanceUntilIdle()
    assertEquals("Add this to my calendar\n\n@file:uploads/trip.ics", gw.calls.single { it.first == "prompt.submit" }.second.string("text"))
    assertTrue(vm.state.value.attachments.isEmpty())
    // The bubble shows what was typed, not the reference.
    assertEquals("Add this to my calendar", vm.state.value.transcript!!.items.filterIsInstance<TranscriptItem.User>().last().text)
  }

  @Test
  fun aPhotoAloneSendsHermesNote() = runTest(dispatcher) {
    val gw = gateway()
    val vm = viewModel(gw)
    advanceUntilIdle()
    vm.attach(listOf("content://photo"))
    advanceUntilIdle()
    vm.send("")
    advanceUntilIdle()
    assertEquals("[User attached image: upload_1.jpg]", gw.calls.single { it.first == "prompt.submit" }.second.string("text"))
  }

  @Test
  fun removingTakesItBackOutAndAFailureSaysWhy() = runTest(dispatcher) {
    val gw = gateway()
    val vm = viewModel(gw)
    advanceUntilIdle()
    vm.attach(listOf("content://photo", "content://gone"))
    advanceUntilIdle()
    val (photo, gone) = vm.state.value.attachments
    assertEquals(Attachment.State.Failed, gone.state)
    assertEquals("Couldn't attach it.", gone.error)
    vm.removeAttachment(photo.id)
    advanceUntilIdle()
    assertEquals("/h/upload_1.jpg", gw.calls.single { it.first == "image.detach" }.second.string("path"))
    assertEquals(listOf(gone.id), vm.state.value.attachments.map { it.id })
  }
}
