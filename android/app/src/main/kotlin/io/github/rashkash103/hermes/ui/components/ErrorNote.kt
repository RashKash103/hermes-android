package io.github.rashkash103.hermes.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.FriendlyError
import io.github.rashkash103.hermes.ui.theme.CodeStyle

/**
 * An error from Hermes or a provider ([FriendlyError]): what went wrong in a sentence, a button
 * for the link it names, and the error as it came under Details, selectable to copy.
 */
@Composable
fun ErrorNote(
  raw: String,
  modifier: Modifier = Modifier,
  style: TextStyle = MaterialTheme.typography.bodyMedium,
  color: Color = MaterialTheme.colorScheme.error,
  tag: String = "error-note",
  /** False where the screen already offers the link (a failed run's Billing). */
  offerLink: Boolean = true,
) {
  val error = FriendlyError.of(raw)
  val uri = LocalUriHandler.current
  var open by rememberSaveable(raw) { mutableStateOf(false) }
  Column(modifier.testTag(tag), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(error.summary, style = style, color = color)
    if ((offerLink && error.link != null) || error.detail != null) {
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        error.link?.takeIf { offerLink }?.let { link ->
          OutlinedButton(onClick = { runCatching { uri.openUri(link.url) } }, modifier = Modifier.testTag("$tag-link")) {
            Text(link.label)
            androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
            Icon(painterResource(R.drawable.ic_open_in_new), null, Modifier.size(16.dp))
          }
        }
        error.detail?.let {
          TextButton(onClick = { open = !open }, modifier = Modifier.testTag("$tag-details")) { Text(if (open) "Hide details" else "Details") }
        }
      }
    }
    AnimatedVisibility(open && error.detail != null) {
      SelectionContainer {
        Text(error.detail.orEmpty(), style = MaterialTheme.typography.bodySmall.merge(CodeStyle), color = LocalContentColor.current.copy(alpha = 0.8f))
      }
    }
  }
}
