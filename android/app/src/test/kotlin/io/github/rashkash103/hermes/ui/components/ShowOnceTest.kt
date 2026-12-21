package io.github.rashkash103.hermes.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShowOnceTest {
  @get:Rule val compose = createComposeRule()

  private var value by mutableStateOf<String?>("Archived a")
  private var onScreen by mutableStateOf(true)
  private val shown = mutableListOf<String>()

  private fun show() = compose.setContent {
    if (onScreen) {
      ShowOnce(value, onShown = { value = null }) {
        shown += it
        awaitCancellation()
      }
    }
  }

  @Test
  fun leavingTheScreenDoesNotBringItBack() {
    show()
    compose.waitForIdle()
    compose.runOnIdle { onScreen = false }
    compose.runOnIdle { onScreen = true }
    compose.waitForIdle()
    assertEquals(listOf("Archived a"), shown)
    assertEquals(null, value)
  }

  @Test
  fun aNewerOneReplacesItAndStays() {
    show()
    compose.waitForIdle()
    compose.runOnIdle { value = "Archived b" }
    compose.waitForIdle()
    assertEquals(listOf("Archived a", "Archived b"), shown)
    assertEquals("Archived b", value)
  }
}
