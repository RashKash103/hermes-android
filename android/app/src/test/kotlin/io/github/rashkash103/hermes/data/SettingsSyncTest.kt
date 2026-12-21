package io.github.rashkash103.hermes.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import io.github.rashkash103.hermes.core.bridge.StateWrite
import io.github.rashkash103.hermes.core.bridge.UserState
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSyncTest {
  private val dir = Files.createTempDirectory("sync").toFile()
  private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private var files = 0

  @After
  fun tearDown() {
    io.cancel()
    dir.deleteRecursively()
  }

  private fun store() = SettingsStore(PreferenceDataStoreFactory.create(scope = io) { dir.resolve("${files++}.preferences_pb") })

  private fun json(s: String) = GatewayJson.parseToJsonElement(s).jsonObject

  /** The bridge's /v1/state: one revisioned object, shared by the phones given it. */
  private class Bridge(var revision: Long = 0, var state: JsonObject = JsonObject(emptyMap())) : StateRemote {
    var offline = false
    var puts = 0

    /** Runs before a write lands, as another phone writing first. */
    var before: (() -> Unit)? = null

    override suspend fun get(): UserState {
      if (offline) throw IOException("offline")
      return UserState(revision, state)
    }

    override suspend fun put(revision: Long, state: JsonObject): StateWrite {
      if (offline) throw IOException("offline")
      before?.invoke()
      before = null
      puts++
      if (revision != this.revision) return StateWrite.Conflict(UserState(this.revision, this.state))
      this.revision++
      this.state = state
      return StateWrite.Saved(this.revision)
    }
  }

  private fun sync(settings: SettingsStore, bridge: Bridge) = SettingsSync(settings, io) { bridge }

  @Test
  fun theFirstPhoneSendsAllItsSettings() = runBlocking {
    val bridge = Bridge()
    val old = store().apply { setAutoFile(false) }
    assertTrue(sync(old, bridge).sync())
    assertEquals(1, bridge.revision)
    assertEquals(
      json("""{"hermes_colors":false,"thinking_words":true,"thinking_faces":false,"auto_file":false}"""),
      bridge.state["settings"],
    )
  }

  @Test
  fun aNewPhoneStartsWithTheUsersSettings() = runBlocking {
    val bridge = Bridge(3, json("""{"settings":{"auto_file":false,"thinking_faces":true,"from_a_later_app":true}}"""))
    val next = store()
    assertTrue(sync(next, bridge).sync())
    assertFalse(next.autoFile.first())
    assertTrue(next.thinkingStyle.first().faces)
    // Nothing changed here, so nothing was written.
    assertEquals(0, bridge.puts)
  }

  @Test
  fun aChangeHereGoesOnTopOfTheOtherPhonesOnes() = runBlocking {
    val bridge = Bridge(3, json("""{"settings":{"auto_file":false},"read":{"s1":5}}"""))
    val phone = store()
    val sync = sync(phone, bridge)
    sync.sync()
    phone.setThinkingFaces(true)
    phone.markPending("thinking_faces")
    // Another phone turns filing back on before this write lands.
    bridge.before = {
      bridge.revision = 4
      bridge.state = json("""{"settings":{"auto_file":true},"read":{"s1":5}}""")
    }
    assertTrue(sync.sync())
    assertEquals(json("""{"settings":{"auto_file":true,"thinking_faces":true},"read":{"s1":5}}"""), bridge.state)
    assertEquals(5, bridge.revision)
    assertTrue(phone.autoFile.first())
    assertTrue(phone.pendingSync().isEmpty())
  }

  @Test
  fun hiddenThreadsFollowTheUserToEveryPhone() = runBlocking {
    val bridge = Bridge(2, json("""{"settings":{"auto_file":true}}"""))
    val one = store()
    val two = store()
    sync(one, bridge).sync()
    sync(two, bridge).sync()

    one.setHidden("s1", true)
    one.markPending(SettingsStore.hiddenName("s1"))
    assertTrue(sync(one, bridge).sync())
    assertEquals(json("""{"auto_file":true,"hidden.s1":true}"""), bridge.state["settings"])
    assertTrue(one.pendingSync().isEmpty())
    assertTrue(sync(two, bridge).sync())
    assertEquals(setOf("s1"), two.hiddenThreads.first())

    // Shown again on the second phone: the first one shows it too.
    two.setHidden("s1", false)
    two.markPending(SettingsStore.hiddenName("s1"))
    assertTrue(sync(two, bridge).sync())
    assertEquals(json("""{"auto_file":true,"hidden.s1":false}"""), bridge.state["settings"])
    assertTrue(two.pendingSync().isEmpty())
    assertTrue(sync(one, bridge).sync())
    assertTrue(one.hiddenThreads.first().isEmpty())
  }

  @Test
  fun offlineChangesWaitForTheNextSync() = runBlocking {
    val bridge = Bridge(1, json("""{"settings":{"auto_file":true}}"""))
    val phone = store()
    val sync = sync(phone, bridge)
    bridge.offline = true
    phone.setAutoFile(false)
    phone.markPending("auto_file")
    assertFalse(sync.sync())
    assertEquals(setOf("auto_file"), phone.pendingSync())

    bridge.offline = false
    assertTrue(sync.sync())
    // The change made offline wins over the older value, rather than being overwritten by it.
    assertFalse(phone.autoFile.first())
    assertEquals(json("""{"auto_file":false}"""), bridge.state["settings"])
  }

  @Test
  fun aSecondChangeDuringTheWriteStaysPending() = runBlocking {
    val phone = store()
    phone.setAutoFile(false)
    phone.markPending("auto_file")
    phone.setAutoFile(true)
    phone.clearPending(mapOf("auto_file" to false))
    assertEquals(setOf("auto_file"), phone.pendingSync())
    phone.clearPending(mapOf("auto_file" to true))
    assertTrue(phone.pendingSync().isEmpty())
  }
}
