package io.github.rashkash103.hermes.data

import android.app.Application
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class TaskerRunnerTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val allowed = listOf(TaskerTask("Battery", "Answers with the battery level"))
  private val runner = TaskerRunner(app) { allowed }

  private fun json(s: String) = GatewayJson.parseToJsonElement(s) as JsonObject

  private fun installTasker() {
    shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = "net.dinglisch.android.taskerm" })
  }

  @Test
  fun statusGoesByWhatsInstalledAndAllowed() {
    assertEquals(TaskerStatus.NotInstalled, runner.status())
    installTasker()
    assertEquals(TaskerStatus.NoPermission, runner.status())
    shadowOf(app).grantPermissions(TaskerProtocol.RUN_PERMISSION)
    // Its prefs can't be read here: nothing says it's off.
    assertEquals(TaskerStatus.Ready, runner.status())
  }

  @Test
  fun listsOnlyTheAllowedTasks() = runBlocking {
    val tasks = runner.tasks()["value"]!!.jsonObject["tasks"]!!.jsonArray
    assertEquals(listOf("Battery"), tasks.map { it.jsonObject["name"]!!.jsonPrimitive.content })
  }

  @Test
  fun refusesATaskTheUserDidntAllow() = runBlocking {
    installTasker()
    shadowOf(app).grantPermissions(TaskerProtocol.RUN_PERMISSION)
    val out = runner.run(json("""{"task":"Wipe phone"}"""))
    assertFalse(out["ok"]!!.jsonPrimitive.boolean)
    assertTrue(out["error"]!!.jsonPrimitive.content.contains("hasn't allowed"))
    assertTrue(shadowOf(app).broadcastIntents.none { it.action?.endsWith("ACTION_TASK") == true })
  }

  @Test
  fun refusesWithoutTheRunPermission() = runBlocking {
    installTasker()
    val out = runner.run(json("""{"task":"Battery"}"""))
    assertTrue(out["error"]!!.jsonPrimitive.content.contains("permission"))
  }

  @Test
  fun runsTheTaskAndHearsItsAnswer() = runBlocking {
    installTasker()
    shadowOf(app).grantPermissions(TaskerProtocol.RUN_PERMISSION)
    val result = async(Dispatchers.IO) { runner.run(json("""{"task":"Battery","inputs":{"unit":"percent","room_":"ends in _"}}""")) }
    var sent = shadowOf(app).broadcastIntents.lastOrNull { it.action == "net.dinglisch.android.tasker.ACTION_TASK" }
    var tries = 0
    while (sent == null && tries++ < 100) {
      delay(20)
      sent = shadowOf(app).broadcastIntents.lastOrNull { it.action == "net.dinglisch.android.tasker.ACTION_TASK" }
    }
    sent!!
    // Play Store Tasker ("…taskerm") still takes the action TaskerIntent names, without the m.
    assertEquals("net.dinglisch.android.taskerm", sent.`package`)
    assertEquals("Battery", sent.getStringExtra(TaskerProtocol.EXTRA_TASK_NAME))
    val vars = sent.getStringArrayListExtra(TaskerProtocol.EXTRA_VAR_NAMES)!!.zip(sent.getStringArrayListExtra(TaskerProtocol.EXTRA_VAR_VALUES)!!).toMap()
    assertEquals("percent", vars["%hermes_unit"])
    // "room_" makes %hermes_room_, which Tasker would refuse: left out.
    assertFalse("%hermes_room_" in vars)
    val id = vars["%hermes_id"]!!
    assertEquals("id:$id", sent.dataString)
    assertFalse(TaskerAnswers.answer("not-$id", "spoofed"))
    assertTrue(TaskerAnswers.answer(id, "81%"))
    val out = result.await()["value"]!!.jsonObject
    assertEquals("Battery", out["task"]!!.jsonPrimitive.content)
    assertTrue(out["finished"]!!.jsonPrimitive.boolean)
    assertEquals("81%", out["output"]!!.jsonPrimitive.content)
    assertTrue(TaskerAnswers.waiting.isEmpty())
  }
}
