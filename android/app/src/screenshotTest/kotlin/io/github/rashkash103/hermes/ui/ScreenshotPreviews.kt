package io.github.rashkash103.hermes.ui

import android.content.res.Configuration.UI_MODE_NIGHT_YES
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import io.github.rashkash103.hermes.core.auth.AuthMethod
import io.github.rashkash103.hermes.core.bridge.PairingInvite
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.data.Transcript
import io.github.rashkash103.hermes.ui.pairing.PairingScreen
import io.github.rashkash103.hermes.ui.pairing.PairingUiState
import io.github.rashkash103.hermes.ui.preview.SampleThreads
import io.github.rashkash103.hermes.ui.signin.ChooseMethodScreen
import io.github.rashkash103.hermes.ui.signin.SignInScreen
import io.github.rashkash103.hermes.ui.signin.SignInUiState
import io.github.rashkash103.hermes.ui.theme.HermesTheme
import io.github.rashkash103.hermes.ui.thread.ThreadScreen
import io.github.rashkash103.hermes.ui.thread.ThreadUiState
import kotlin.time.Duration.Companion.seconds

/** Light and dark, phone sized. */
@Preview(name = "light", device = "spec:width=411dp,height=891dp", showSystemUi = false)
@Preview(name = "dark", device = "spec:width=411dp,height=891dp", uiMode = UI_MODE_NIGHT_YES)
annotation class PhonePreviews

@Composable
private fun Thread(state: ThreadUiState) = HermesTheme(dynamicColor = false) {
  ThreadScreen(state, onSend = {}, onStop = {}, onAnswer = { _, _, _ -> }, onNewThread = {}, onDismissError = {}, onUnpair = {})
}

@Composable
private fun Pairing(state: PairingUiState) = HermesTheme(dynamicColor = false) {
  PairingScreen(state, onScanned = {}, onManual = { _, _ -> }, onConfirm = {}, onDismiss = {}, cameraAvailable = false)
}

@PreviewTest
@PhonePreviews
@Composable
fun ThreadRunning() = Thread(ThreadUiState(SampleThreads.running, ConnectionState.Connected))

@PreviewTest
@PhonePreviews
@Composable
fun ThreadFinished() = Thread(ThreadUiState(SampleThreads.finished, ConnectionState.Connected))

@PreviewTest
@PhonePreviews
@Composable
fun ThreadQuestion() = Thread(ThreadUiState(SampleThreads.question, ConnectionState.Connected))

@PreviewTest
@PhonePreviews
@Composable
fun ThreadApproval() = Thread(ThreadUiState(SampleThreads.approval, ConnectionState.Connected))

@PreviewTest
@PhonePreviews
@Composable
fun ThreadOffline() = Thread(ThreadUiState(SampleThreads.finished, ConnectionState.Waiting(2.seconds, "closed")))

@PreviewTest
@PhonePreviews
@Composable
fun ThreadEmpty() = Thread(ThreadUiState(Transcript("s1"), ConnectionState.Connected))

@PreviewTest
@PhonePreviews
@Composable
fun PairingManual() = Pairing(PairingUiState())

@PreviewTest
@PhonePreviews
@Composable
fun PairingError() = Pairing(PairingUiState(error = "That code is wrong, expired, or already used."))

@PreviewTest
@PhonePreviews
@Composable
fun PairingConfirm() = Pairing(PairingUiState(invite = PairingInvite("https://hermes.example.ts.net", "ABCDE-FGHIJ")))

@Composable
private fun SignIn(state: SignInUiState) = HermesTheme(dynamicColor = false) {
  SignInScreen(
    state = state,
    title = "Sign in to hermes-bridge.example.com",
    subtitle = "The bridge asks you to sign in before this phone can pair.",
    secondaryLabel = "Cancel",
    onBrowser = {},
    onToken = {},
    onPassword = { _, _ -> },
    onSecondary = {},
  )
}

@PreviewTest
@PhonePreviews
@Composable
fun SignInBrowser() = SignIn(SignInUiState(method = AuthMethod.Oidc("https://auth.example.com/application/o/hermes", "app")))

@PreviewTest
@PhonePreviews
@Composable
fun SignInPassword() = SignIn(SignInUiState(method = AuthMethod.Basic, error = "The bridge didn't accept that sign-in. Check it and try again."))

@PreviewTest
@PhonePreviews
@Composable
fun SignInChooseMethod() = HermesTheme(dynamicColor = false) { ChooseMethodScreen("hermes-bridge.example.com", {}, {}) }
