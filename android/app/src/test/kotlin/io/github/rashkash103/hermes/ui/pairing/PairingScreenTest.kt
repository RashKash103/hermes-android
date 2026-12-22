package io.github.rashkash103.hermes.ui.pairing

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.rashkash103.hermes.core.bridge.PairingInvite
import io.github.rashkash103.hermes.ui.theme.HermesTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PairingScreenTest {
  @get:Rule(order = 0) val retry = io.github.rashkash103.hermes.testing.RetryReentrantMeasure()

  @get:Rule(order = 1) val compose = createComposeRule()

  private val manual = mutableListOf<Pair<String, String>>()
  private var confirms = 0

  private fun show(state: PairingUiState) = compose.setContent {
    HermesTheme(dynamicColor = false) {
      PairingScreen(
        state = state,
        onScanned = {},
        onManual = { u, c -> manual += u to c },
        onConfirm = { confirms++ },
        onDismiss = {},
        cameraAvailable = false,
      )
    }
  }

  @Test
  fun manualEntry() {
    show(PairingUiState())
    compose.onNodeWithTag("pairing-url").performScrollTo().performTextClearance()
    compose.onNodeWithTag("pairing-url").performTextInput("https://hermes.example")
    compose.onNodeWithTag("pairing-code").performTextInput("abcde-fghij")
    compose.onNodeWithTag("pairing-continue").performScrollTo().performClick()
    assertEquals(listOf("https://hermes.example" to "ABCDE-FGHIJ"), manual)
  }

  @Test
  fun aFailedCodeLeavesTheCodePageWithItsAddress() {
    val edits = mutableListOf<Pair<String, String>>()
    // With a camera, a failure on the code page still shows the code page, address kept.
    compose.setContent {
      HermesTheme(dynamicColor = false) {
        PairingScreen(
          state = PairingUiState(error = EXPIRED, typing = true, url = "https://hermes.example", code = ""),
          onScanned = {}, onManual = { u, c -> manual += u to c }, onConfirm = {}, onDismiss = {},
          cameraAvailable = true,
          onEdit = { u, c -> edits += u to c },
        )
      }
    }
    compose.onNodeWithTag("pairing-error").performScrollTo().assertIsDisplayed()
    compose.onNodeWithTag("pairing-code").performScrollTo().performTextInput("k4phs-4q6jt")
    // The view model hears the new code (and puts the error away); the address is still there.
    compose.waitForIdle()
    assertEquals("https://hermes.example" to "K4PHS-4Q6JT", edits.last())
    compose.onNodeWithTag("pairing-continue").performScrollTo().performClick()
    assertEquals(listOf("https://hermes.example" to "K4PHS-4Q6JT"), manual)
  }

  @Test
  fun pastingInviteFillsBothFields() {
    show(PairingUiState())
    compose.onNodeWithTag("pairing-url").performScrollTo().performTextClearance()
    compose.onNodeWithTag("pairing-url")
      .performTextInput("hermesbridge://pair?v=1&url=https%3A%2F%2Fhermes.example&code=ABCDE-FGHIJ")
    compose.onNodeWithTag("pairing-continue").performScrollTo().performClick()
    assertEquals(listOf("https://hermes.example" to "ABCDE-FGHIJ"), manual)
  }

  @Test
  fun confirmDialogNamesTheBridge() {
    show(PairingUiState(invite = PairingInvite("https://hermes.example:8443", "ABCDE-FGHIJ")))
    compose.onNodeWithText("Pair with hermes.example:8443?").assertIsDisplayed()
    compose.onNodeWithTag("pairing-confirm").performClick()
    assertEquals(1, confirms)
  }

  @Test
  fun busyHidesButtons() {
    show(PairingUiState(busy = true, invite = PairingInvite("https://hermes.example", "X")))
    compose.onNodeWithTag("pairing-busy").assertIsDisplayed()
  }

  @Test
  fun showsError() {
    show(PairingUiState(error = "That code is wrong"))
    compose.onNodeWithTag("pairing-error").performScrollTo().assertIsDisplayed()
  }
}
