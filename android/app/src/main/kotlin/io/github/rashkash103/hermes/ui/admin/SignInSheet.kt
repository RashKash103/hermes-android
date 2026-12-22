package io.github.rashkash103.hermes.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/** An MCP server's sign-in: the provider's page opens in the browser, and the sheet waits for it to come back. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SignInSheet(state: SignInState, onRetry: () -> Unit, onPaste: (String) -> Boolean, onDismiss: () -> Unit) {
  val uri = LocalUriHandler.current
  val waiting = state.phase as? SignInState.Phase.Waiting
  // Opens the page once, as soon as Hermes has made it.
  LaunchedEffect(waiting?.authUrl) { waiting?.let { runCatching { uri.openUri(it.authUrl) } } }
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), modifier = Modifier.testTag("sign-in-sheet")) {
    SignInForm(state, onOpen = { url -> runCatching { uri.openUri(url) } }, onRetry = onRetry, onPaste = onPaste, onCancel = onDismiss)
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SignInForm(state: SignInState, onOpen: (String) -> Unit, onRetry: () -> Unit, onPaste: (String) -> Boolean, onCancel: () -> Unit) {
  // Not saved across recreation: the address carries a one-time code.
  var address by remember { mutableStateOf("") }
  var wrong by remember { mutableStateOf(false) }
  Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    Text("Sign in to ${state.name}", style = MaterialTheme.typography.headlineSmall)
    when (val p = state.phase) {
      SignInState.Phase.Starting, SignInState.Phase.Finishing -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LoadingIndicator(Modifier.size(40.dp))
        Text(if (p == SignInState.Phase.Starting) "Hermes is making the sign-in page…" else "Hermes is finishing the sign-in…", style = MaterialTheme.typography.bodyLarge)
      }
      is SignInState.Phase.Waiting -> {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          LoadingIndicator(Modifier.size(40.dp))
          Text(
            if (p.catches) "Finish in your browser. It comes back here on its own." else "Finish in your browser, then paste the address it ends on.",
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
          )
        }
        Text(
          "Hermes keeps the sign-in; the phone only passes back the one-time code. If the browser ends on a page that won't load, paste its address:",
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
          address,
          {
            address = it
            wrong = false
          },
          label = { Text("Address it ended on") },
          placeholder = { Text("http://127.0.0.1:…/callback?code=…") },
          isError = wrong,
          supportingText = if (wrong) {
            { Text("That address has no sign-in in it.") }
          } else {
            null
          },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("sign-in-paste"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(onClick = { onOpen(p.authUrl) }, modifier = Modifier.testTag("sign-in-open")) { Text("Open the page again") }
          Button(onClick = { wrong = !onPaste(address) }, enabled = address.isNotBlank(), modifier = Modifier.testTag("sign-in-use")) { Text("Use it") }
        }
      }
      is SignInState.Phase.Failed -> {
        Text(p.why, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("sign-in-failed"))
        Button(onClick = onRetry, modifier = Modifier.testTag("sign-in-retry")) { Text("Try again") }
      }
    }
    TextButton(onClick = onCancel, modifier = Modifier.align(Alignment.End).testTag("sign-in-cancel")) {
      Text(if (state.phase is SignInState.Phase.Failed) "Close" else "Cancel")
    }
  }
}
