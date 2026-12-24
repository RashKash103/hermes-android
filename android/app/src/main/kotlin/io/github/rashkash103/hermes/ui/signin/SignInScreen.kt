package io.github.rashkash103.hermes.ui.signin

import android.content.ActivityNotFoundException
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.core.auth.AuthMethod

/**
 * Signs in with [method] and calls [onSignedIn] once the credential is saved. [onSignedIn]
 * returns an error to show if what it does with the sign-in fails (pairing refused it).
 */
@Composable
fun SignInRoute(
  method: AuthMethod,
  title: String,
  subtitle: String,
  secondaryLabel: String,
  onSecondary: () -> Unit,
  onSignedIn: suspend () -> String?,
  viewModel: SignInViewModel = hiltViewModel(),
) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  LaunchedEffect(method) { viewModel.start(method) }
  LaunchedEffect(state.signedIn) {
    if (state.signedIn) viewModel.consumed(onSignedIn())
  }
  BrowserLauncher(state.browserUrl, viewModel::browserOpened)
  // Coming back from the browser without a redirect means the user backed out.
  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.browserDismissed() }
  SignInScreen(
    state = state.copy(method = state.method ?: method),
    title = title,
    subtitle = subtitle,
    secondaryLabel = secondaryLabel,
    onBrowser = viewModel::openBrowser,
    onToken = viewModel::submitToken,
    onPassword = viewModel::submitPassword,
    onSecondary = onSecondary,
  )
}

/** Signing in again while paired, after the provider refused to renew the sign-in. */
@Composable
fun ReSignInRoute(onUnpair: () -> Unit, viewModel: SignInViewModel = hiltViewModel()) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  LaunchedEffect(Unit) { viewModel.startWithStored() }
  val method = state.method ?: return
  var unpairing by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
  if (unpairing) {
    io.github.rashkash103.hermes.ui.settings.UnpairConfirm(onDismiss = { unpairing = false }, onUnpair = { unpairing = false; onUnpair() })
  }
  SignInRoute(
    method = method,
    title = "Sign in again",
    subtitle = "The bridge no longer accepts your sign-in. Sign in again to pick up where you left off.",
    secondaryLabel = "Unpair",
    onSecondary = { unpairing = true },
    onSignedIn = { null },
    viewModel = viewModel,
  )
}

@Composable
private fun BrowserLauncher(url: String?, onOpened: (failed: Boolean) -> Unit) {
  val context = LocalContext.current
  LaunchedEffect(url) {
    if (url == null) return@LaunchedEffect
    val failed = try {
      CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, url.toUri())
      false
    } catch (_: ActivityNotFoundException) {
      true
    }
    onOpened(failed)
  }
}

@Composable
fun SignInScreen(
  state: SignInUiState,
  title: String,
  subtitle: String,
  secondaryLabel: String,
  onBrowser: () -> Unit,
  onToken: (String) -> Unit,
  onPassword: (String, String) -> Unit,
  onSecondary: () -> Unit,
) {
  // Buttons sit together at the end, as on every form: the way out beside the way in.
  val secondary = @Composable {
    TextButton(onClick = onSecondary, enabled = !state.busy, modifier = Modifier.testTag("signin-secondary")) {
      Text(secondaryLabel)
    }
  }
  SignInScaffold(title, subtitle, error = state.error) {
    when (val method = state.method) {
      is AuthMethod.Oidc -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
          "You'll sign in with ${method.host} in your browser.",
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center,
        )
        ColumnScopeEnd {
          secondary()
          Spacer(Modifier.size(8.dp))
          if (state.busy) {
            LoadingIndicator(Modifier.size(40.dp).testTag("signin-busy"))
          } else {
            Button(onClick = onBrowser, modifier = Modifier.weight(1f, fill = false).testTag("signin-browser")) {
              Icon(painterResource(R.drawable.ic_open_in_new), contentDescription = null, Modifier.size(ButtonDefaults.IconSize))
              Spacer(Modifier.size(ButtonDefaults.IconSpacing))
              Text("Sign in with ${method.host}", maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
          }
        }
      }
      AuthMethod.Token -> TokenForm(state.busy, secondary, onToken)
      AuthMethod.Basic -> PasswordForm(state.busy, secondary, onPassword)
      AuthMethod.None, null -> {
        LoadingIndicator(Modifier.size(48.dp))
        ColumnScopeEnd { secondary() }
      }
    }
  }
}

@Composable
private fun TokenForm(busy: Boolean, secondary: @Composable () -> Unit, onToken: (String) -> Unit) {
  var token by rememberSaveable { mutableStateOf("") }
  Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
    OutlinedTextField(
      value = token,
      onValueChange = { token = it },
      label = { Text("Token") },
      leadingIcon = { Icon(painterResource(R.drawable.ic_key), contentDescription = null) },
      singleLine = true,
      visualTransformation = PasswordVisualTransformation(),
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
      keyboardActions = KeyboardActions(onDone = { if (!busy) onToken(token) }),
      modifier = Modifier.fillMaxWidth().testTag("signin-token"),
    )
    SubmitButton(busy, secondary) { onToken(token) }
  }
}

@Composable
private fun PasswordForm(busy: Boolean, secondary: @Composable () -> Unit, onPassword: (String, String) -> Unit) {
  var user by rememberSaveable { mutableStateOf("") }
  var password by rememberSaveable { mutableStateOf("") }
  Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
    OutlinedTextField(
      value = user,
      onValueChange = { user = it },
      label = { Text("Username") },
      leadingIcon = { Icon(painterResource(R.drawable.ic_person), contentDescription = null) },
      singleLine = true,
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next, autoCorrectEnabled = false),
      modifier = Modifier.fillMaxWidth().testTag("signin-user"),
    )
    OutlinedTextField(
      value = password,
      onValueChange = { password = it },
      label = { Text("Password") },
      leadingIcon = { Icon(painterResource(R.drawable.ic_key), contentDescription = null) },
      singleLine = true,
      visualTransformation = PasswordVisualTransformation(),
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
      keyboardActions = KeyboardActions(onDone = { if (!busy) onPassword(user, password) }),
      modifier = Modifier.fillMaxWidth().testTag("signin-password"),
    )
    SubmitButton(busy, secondary) { onPassword(user, password) }
  }
}

@Composable
private fun ColumnScopeEnd(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) =
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) { content() }

@Composable
private fun SubmitButton(busy: Boolean, secondary: @Composable () -> Unit, onClick: () -> Unit) = ColumnScopeEnd {
  val focus = LocalFocusManager.current
  secondary()
  Spacer(Modifier.size(8.dp))
  if (busy) {
    LoadingIndicator(Modifier.size(40.dp).testTag("signin-busy"))
  } else {
    Button(
      onClick = {
        focus.clearFocus()
        onClick()
      },
      modifier = Modifier.testTag("signin-submit"),
    ) { Text("Sign in") }
  }
}

private enum class Choice(val label: String, val icon: Int) {
  Browser("Browser", R.drawable.ic_open_in_new),
  Token("Token", R.drawable.ic_key),
  Password("Password", R.drawable.ic_person),
}

/**
 * For a typed pairing code when a proxy in front of the bridge hides its settings: the user says
 * how the proxy signs them in, as they would in the Hermes app.
 */
@Composable
fun ChooseMethodScreen(host: String, onChosen: (AuthMethod) -> Unit, onCancel: () -> Unit) {
  var choice by rememberSaveable { mutableStateOf(Choice.Browser) }
  var issuer by rememberSaveable { mutableStateOf("https://") }
  var clientId by rememberSaveable { mutableStateOf("") }
  var error by rememberSaveable { mutableStateOf<String?>(null) }
  SignInScaffold(
    title = "Sign in to $host",
    subtitle = "Something in front of the bridge asks for a sign-in first. Choose how you sign in there.",
    error = error,
  ) {
    Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
      Choice.entries.forEachIndexed { index, c ->
        ToggleButton(
          checked = choice == c,
          onCheckedChange = {
            choice = c
            error = null
          },
          shapes = when (index) {
            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
            Choice.entries.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
          },
          modifier = Modifier.semantics { role = Role.RadioButton }.testTag("signin-choice-${c.name.lowercase()}"),
        ) {
          Icon(painterResource(c.icon), contentDescription = null, Modifier.size(ToggleButtonDefaults.IconSize))
          Spacer(Modifier.size(ToggleButtonDefaults.IconSpacing))
          Text(c.label)
        }
      }
    }
    AnimatedContent(choice, label = "method") { c ->
      Text(
        when (c) {
          Choice.Browser -> "An OpenID Connect provider such as Authentik, Keycloak or Authelia."
          Choice.Token -> "A token you paste, sent as a bearer token."
          Choice.Password -> "A username and password, sent with HTTP basic auth."
        },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth(),
      )
    }
    if (choice == Choice.Browser) {
      OutlinedTextField(
        value = issuer,
        onValueChange = { issuer = it },
        label = { Text("Issuer URL") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth().testTag("signin-issuer"),
      )
      OutlinedTextField(
        value = clientId,
        onValueChange = { clientId = it },
        label = { Text("Client ID") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
        modifier = Modifier.fillMaxWidth().testTag("signin-client-id"),
      )
    }
    ColumnScopeEnd {
      TextButton(onClick = onCancel) { Text("Cancel") }
      Spacer(Modifier.size(8.dp))
      Button(
        onClick = {
          val method = when (choice) {
            Choice.Browser -> AuthMethod.oidc(issuer, clientId, null, null)
            Choice.Token -> AuthMethod.Token
            Choice.Password -> AuthMethod.Basic
          }
          if (method == null) error = "Enter the provider's https:// issuer URL and the app's client ID." else onChosen(method)
        },
        modifier = Modifier.testTag("signin-choose"),
      ) { Text("Continue") }
    }
  }
}

@Composable
private fun SignInScaffold(title: String, subtitle: String, error: String?, content: @Composable () -> Unit) {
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
          .clip(MaterialShapes.Cookie6Sided.toShape())
          .background(MaterialTheme.colorScheme.tertiaryContainer),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          painterResource(R.drawable.ic_lock),
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onTertiaryContainer,
          modifier = Modifier.size(44.dp),
        )
      }
      Text(title, style = MaterialTheme.typography.headlineMediumEmphasized, textAlign = TextAlign.Center)
      Text(
        subtitle,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
      )
      Column(
        Modifier.widthIn(max = 480.dp).fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        // Above the form, so the keyboard never hides it.
        error?.let {
          Card(
            colors = CardDefaults.cardColors(
              containerColor = MaterialTheme.colorScheme.errorContainer,
              contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ),
            modifier = Modifier.fillMaxWidth().testTag("signin-error"),
          ) {
            Text(it, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
          }
        }
        content()
      }
    }
  }
}
