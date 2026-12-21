package io.github.rashkash103.hermes.ui.signin

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.rashkash103.hermes.core.auth.AuthMethod
import io.github.rashkash103.hermes.ui.theme.HermesTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SignInScreenTest {
  @get:Rule(order = 0) val retry = io.github.rashkash103.hermes.testing.RetryReentrantMeasure()

  @get:Rule(order = 1) val compose = createComposeRule()

  private var browser = 0
  private val tokens = mutableListOf<String>()
  private val passwords = mutableListOf<Pair<String, String>>()
  private var secondary = 0

  private fun show(state: SignInUiState) = compose.setContent {
    HermesTheme(dynamicColor = false) {
      SignInScreen(
        state = state,
        title = "Sign in to bridge.example",
        subtitle = "The bridge asks you to sign in.",
        secondaryLabel = "Cancel",
        onBrowser = { browser++ },
        onToken = { tokens += it },
        onPassword = { u, p -> passwords += u to p },
        onSecondary = { secondary++ },
      )
    }
  }

  @Test
  fun oidcOpensTheBrowser() {
    show(SignInUiState(method = AuthMethod.Oidc("https://auth.example/o", "app")))
    compose.onNodeWithText("Sign in with auth.example").performScrollTo().performClick()
    assertEquals(1, browser)
  }

  @Test
  fun busyHidesTheButton() {
    show(SignInUiState(method = AuthMethod.Oidc("https://auth.example/o", "app"), busy = true))
    compose.onNodeWithTag("signin-busy").assertIsDisplayed()
    assertTrue(compose.onAllNodes(androidx.compose.ui.test.hasTestTag("signin-browser")).fetchSemanticsNodes().isEmpty())
  }

  @Test
  fun tokenForm() {
    show(SignInUiState(method = AuthMethod.Token))
    compose.onNodeWithTag("signin-token").performScrollTo().performTextInput("abc123")
    compose.onNodeWithTag("signin-submit").performScrollTo().performClick()
    assertEquals(listOf("abc123"), tokens)
  }

  @Test
  fun passwordFormAndError() {
    show(SignInUiState(method = AuthMethod.Basic, error = "The bridge didn't accept that sign-in."))
    compose.onNodeWithTag("signin-error").performScrollTo().assertIsDisplayed()
    compose.onNodeWithTag("signin-user").performScrollTo().performTextInput("rony")
    compose.onNodeWithTag("signin-password").performScrollTo().performTextInput("hunter2")
    compose.onNodeWithTag("signin-submit").performScrollTo().performClick()
    assertEquals(listOf("rony" to "hunter2"), passwords)
    compose.onNodeWithTag("signin-secondary").performScrollTo().performClick()
    assertEquals(1, secondary)
  }

  @Test
  fun choosingAMethod() {
    val chosen = mutableListOf<AuthMethod>()
    compose.setContent {
      HermesTheme(dynamicColor = false) { ChooseMethodScreen("bridge.example", { chosen += it }, {}) }
    }
    // OIDC needs an https issuer and a client ID.
    compose.onNodeWithTag("signin-choose").performScrollTo().performClick()
    compose.onNodeWithTag("signin-error").performScrollTo().assertIsDisplayed()
    compose.onNodeWithTag("signin-issuer").performScrollTo().performTextClearance()
    compose.onNodeWithTag("signin-issuer").performTextInput("https://auth.example/application/o/hermes/")
    compose.onNodeWithTag("signin-client-id").performScrollTo().performTextInput("hermes-android")
    compose.onNodeWithTag("signin-choose").performScrollTo().performClick()
    compose.onNodeWithTag("signin-choice-password").performScrollTo().performClick()
    compose.onNodeWithTag("signin-choose").performScrollTo().performClick()
    assertEquals(listOf(AuthMethod.Oidc("https://auth.example/application/o/hermes", "hermes-android"), AuthMethod.Basic), chosen)
  }
}
