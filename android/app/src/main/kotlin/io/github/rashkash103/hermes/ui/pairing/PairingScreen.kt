package io.github.rashkash103.hermes.ui.pairing

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.core.bridge.PairingInvite
import io.github.rashkash103.hermes.ui.signin.ChooseMethodScreen
import io.github.rashkash103.hermes.ui.signin.SignInRoute

@Composable
fun PairingRoute(initialLink: String?, viewModel: PairingViewModel = hiltViewModel()) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  rememberSaveable(initialLink) {
    initialLink?.let(viewModel::offer)
    true
  }
  val signIn = state.signIn
  when {
    state.chooseMethod -> ChooseMethodScreen(state.host, viewModel::chooseMethod, viewModel::cancelSignIn)
    signIn != null -> SignInRoute(
      method = signIn,
      title = "Sign in to ${state.host}",
      subtitle = "The bridge asks you to sign in before this phone can pair.",
      secondaryLabel = "Cancel",
      onSecondary = viewModel::cancelSignIn,
      onSignedIn = viewModel::pairSignedIn,
    )
    else -> PairingScreen(
      state = state,
      onScanned = { viewModel.offer(it) },
      onManual = viewModel::offerManual,
      onConfirm = viewModel::pair,
      onTyping = viewModel::setTyping,
      onEdit = viewModel::edit,
      onDismiss = viewModel::dismissInvite,
      certificate = { io.github.rashkash103.hermes.ui.settings.ClientCertificateSection(Modifier.widthIn(max = 480.dp)) },
    )
  }
}

private enum class Mode { Scan, Type }

@Composable
fun PairingScreen(
  state: PairingUiState,
  onScanned: (String) -> Unit,
  onManual: (url: String, code: String) -> Unit,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
  cameraAvailable: Boolean = true,
  /** The client certificate section: a bridge behind mutual TLS can't be reached without one. */
  certificate: @Composable () -> Unit = {},
  /** Tells the view model which page shows, and what's typed, so both outlast sign-in and errors. */
  onTyping: (Boolean) -> Unit = {},
  onEdit: (url: String, code: String) -> Unit = { _, _ -> },
) {
  var mode by rememberSaveable { mutableStateOf(if (cameraAvailable && !state.typing) Mode.Scan else Mode.Type) }
  Scaffold { padding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding)
        .imePadding()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 24.dp, vertical = 16.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
      Spacer(Modifier.height(24.dp))
      Box(
        Modifier
          .size(96.dp)
          .clip(MaterialShapes.Cookie9Sided.toShape())
          .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
      ) {
        io.github.rashkash103.hermes.ui.mascot.Turtle(io.github.rashkash103.hermes.ui.mascot.TurtleMood.Happy, size = 84.dp)
      }
      Text(
        "Pair with your bridge",
        style = MaterialTheme.typography.headlineMediumEmphasized,
        textAlign = TextAlign.Center,
      )
      Text(
        "On the server, run hermes-android-bridge pair, then scan the code it shows.",
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
      )

      ModeToggle(mode, cameraAvailable) {
        mode = it
        onTyping(it == Mode.Type)
      }

      AnimatedContent(targetState = mode, label = "pairing-mode", modifier = Modifier.widthIn(max = 480.dp)) { m ->
        when (m) {
          Mode.Scan -> ScanPane(onScanned)
          Mode.Type -> ManualPane(onManual, busy = state.busy, initialUrl = state.url, initialCode = state.code, onEdit = onEdit)
        }
      }

      state.error?.let {
        Card(
          colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
          ),
          modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp).testTag("pairing-error"),
        ) {
          Text(it, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
        }
      }
      certificate()
    }
  }

  state.invite?.let { invite -> ConfirmDialog(invite, state.busy, onConfirm, onDismiss) }
}

@Composable
private fun ModeToggle(mode: Mode, cameraAvailable: Boolean, onMode: (Mode) -> Unit) {
  androidx.compose.foundation.layout.Row(
    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
  ) {
    val options = listOf(Mode.Scan to "Scan code", Mode.Type to "Enter code")
    options.forEachIndexed { index, (m, label) ->
      ToggleButton(
        checked = mode == m,
        onCheckedChange = { onMode(m) },
        enabled = m != Mode.Scan || cameraAvailable,
        shapes = when (index) {
          0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
          else -> ButtonGroupDefaults.connectedTrailingButtonShapes()
        },
        modifier = Modifier.semantics { role = Role.RadioButton },
      ) {
        Icon(
          painterResource(if (m == Mode.Scan) R.drawable.ic_qr_code_scanner else R.drawable.ic_keyboard),
          contentDescription = null,
          modifier = Modifier.size(ToggleButtonDefaults.IconSize),
        )
        Spacer(Modifier.size(ToggleButtonDefaults.IconSpacing))
        Text(label)
      }
    }
  }
}

@Composable
private fun ScanPane(onScanned: (String) -> Unit) {
  val context = LocalContext.current
  var granted by rememberSaveable {
    mutableStateOf(
      ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
    )
  }
  val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
  Box(
    Modifier
      .fillMaxWidth()
      .aspectRatio(1f)
      .clip(MaterialTheme.shapes.extraLarge)
      .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    contentAlignment = Alignment.Center,
  ) {
    if (granted) {
      QrScanner(onCode = onScanned, modifier = Modifier.fillMaxSize().testTag("qr-scanner"))
    } else {
      Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
          "Hermes needs the camera to scan the pairing code.",
          textAlign = TextAlign.Center,
          modifier = Modifier.padding(horizontal = 24.dp),
        )
        Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
      }
    }
  }
}

@Composable
private fun ManualPane(
  onManual: (String, String) -> Unit,
  busy: Boolean,
  initialUrl: String = "https://",
  initialCode: String = "",
  onEdit: (String, String) -> Unit = { _, _ -> },
) {
  var url by rememberSaveable { mutableStateOf(initialUrl) }
  // Keyed by what the view model holds: a failed code it cleared clears here too.
  var code by rememberSaveable(initialCode) { mutableStateOf(initialCode) }
  LaunchedEffect(url, code) { onEdit(url, code) }
  Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
    OutlinedTextField(
      value = url,
      onValueChange = { text ->
        // Pasting a whole invite link fills both fields.
        val invite = PairingInvite.parse(text)
        if (invite != null) {
          url = invite.bridgeUrl
          code = invite.code
        } else {
          url = text
        }
      },
      label = { Text("Bridge address") },
      singleLine = true,
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
      modifier = Modifier.fillMaxWidth().testTag("pairing-url"),
    )
    OutlinedTextField(
      value = code,
      onValueChange = { code = it.uppercase() },
      label = { Text("Pairing code") },
      placeholder = { Text("XXXXX-XXXXX") },
      singleLine = true,
      keyboardOptions = KeyboardOptions(
        capitalization = KeyboardCapitalization.Characters,
        autoCorrectEnabled = false,
        imeAction = ImeAction.Done,
      ),
      modifier = Modifier.fillMaxWidth().testTag("pairing-code"),
    )
    Button(
      onClick = { onManual(url, code) },
      enabled = !busy,
      modifier = Modifier.align(Alignment.End).testTag("pairing-continue"),
    ) { Text("Continue") }
  }
}

@Composable
private fun ConfirmDialog(invite: PairingInvite, busy: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
  val host = runCatching { java.net.URI(invite.bridgeUrl).authority }.getOrNull() ?: invite.bridgeUrl
  AlertDialog(
    onDismissRequest = { if (!busy) onDismiss() },
    icon = { Icon(painterResource(R.drawable.ic_link), contentDescription = null) },
    title = { Text("Pair with $host?") },
    text = {
      Text(
        "This phone will be able to read and run your Hermes threads. " +
          "Only pair with a bridge you run.",
      )
    },
    confirmButton = {
      if (busy) {
        LoadingIndicator(Modifier.size(40.dp).testTag("pairing-busy"))
      } else {
        TextButton(onClick = onConfirm, modifier = Modifier.testTag("pairing-confirm")) { Text("Pair") }
      }
    },
    dismissButton = { if (!busy) TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}
