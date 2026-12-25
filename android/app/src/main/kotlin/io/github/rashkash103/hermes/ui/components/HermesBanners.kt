package io.github.rashkash103.hermes.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.GlobalState

/**
 * App-wide news from Hermes' broadcasts: its setup failed, Nous Portal wants a browser check before
 * the free tier works, or Hermes is driving its own screen.
 */
@Composable
fun HermesBanners(
  global: GlobalState,
  onDismissSetup: () -> Unit,
  onDismissChallenge: () -> Unit,
  modifier: Modifier = Modifier,
  onDismissAuth: (String) -> Unit = {},
  onRecheckAuth: (String) -> Unit = {},
) {
  val uri = LocalUriHandler.current
  val colors = MaterialTheme.colorScheme
  Column(modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
    Banner(
      visible = global.setupError != null,
      icon = R.drawable.ic_error,
      text = "Hermes isn't set up: ${global.setupError.orEmpty()}",
      container = colors.errorContainer,
      content = colors.onErrorContainer,
      onDismiss = onDismissSetup,
      tag = "banner-setup",
    )
    val challenge = global.challengeUrl
    Banner(
      visible = challenge != null,
      icon = R.drawable.ic_warning,
      text = global.challengeMessage ?: "Nous Portal needs a quick check in the browser before the free tier works.",
      container = colors.tertiaryContainer,
      content = colors.onTertiaryContainer,
      onDismiss = onDismissChallenge,
      action = "Open" to {
        challenge?.let(uri::openUri)
        onDismissChallenge()
      },
      tag = "banner-challenge",
    )
    // One per sign-in that stopped working: Hermes can't use that provider until it's renewed
    // where Hermes runs. The phone holds no provider credentials, so it can only check again.
    global.staleAuth.forEach { a ->
      Banner(
        visible = true,
        icon = R.drawable.ic_warning,
        text = buildString {
          append("Hermes' sign-in to ").append(a.label).append(" stopped working")
          a.why?.let { append(": ").append(it) }
          append(".")
          if (a.command.isNotBlank()) append(" Run ").append(a.command).append(" where Hermes runs.")
        },
        container = colors.errorContainer,
        content = colors.onErrorContainer,
        onDismiss = { onDismissAuth(a.provider) },
        action = "Check again" to { onRecheckAuth(a.provider) },
        tag = "banner-auth-${a.provider}",
      )
    }
    val display = global.display
    Banner(
      visible = display?.running == true,
      icon = R.drawable.ic_visibility,
      text = if (display?.heldByHuman == true) "Someone is controlling Hermes' screen." else "Hermes is using its own screen.",
      container = colors.surfaceContainerHigh,
      content = colors.onSurface,
      onDismiss = null,
      tag = "banner-display",
    )
  }
}

@Composable
private fun Banner(
  visible: Boolean,
  icon: Int,
  text: String,
  container: Color,
  content: Color,
  onDismiss: (() -> Unit)?,
  tag: String,
  action: Pair<String, () -> Unit>? = null,
) {
  AnimatedVisibility(visible, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
    Surface(color = container, contentColor = content, modifier = Modifier.fillMaxWidth().testTag(tag)) {
      Row(
        Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp).padding(vertical = if (onDismiss == null && action == null) 8.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Icon(painterResource(icon), null, Modifier.size(20.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        action?.let { (label, run) -> TextButton(onClick = run) { Text(label) } }
        if (onDismiss != null) IconButton(onClick = onDismiss) { Icon(painterResource(R.drawable.ic_close), "Dismiss") }
      }
    }
  }
}
