package io.github.rashkash103.hermes.push

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class NotifierReadTest {
  @Test
  fun readingAThreadTakesDownItsFinishedRunsOnly() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    val notifier = Notifier(app, PushState(app))
    val shade = app.getSystemService(NotificationManager::class.java)
    fun tags() = shade.activeNotifications.map { it.tag }.toSet()
    notifier.runEnded(RunNotice("turn:1", "a", "Hermes finished", "Hi", preview = "Hi"))
    notifier.runEnded(RunNotice("turn:2", "a", "Hermes ran into an error", "Tap", failed = true))
    notifier.runEnded(RunNotice("turn:3", "b", "Hermes finished", "Hi"))
    notifier.prompt(PromptNotice("prompt:1", "a", "Approve a command?", "ls"))
    assertEquals(setOf("turn:1", "turn:2", "turn:3", "prompt:1"), tags())
    notifier.read("a")
    // The approval still waits for an answer.
    assertEquals(setOf("turn:3", "prompt:1"), tags())
  }
}
