package io.github.rashkash103.hermes.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * A thin bar across the top while a screen reads in the background, e.g. on opening it. Pull to
 * refresh keeps its own indicator for when the person asked; this one is barely there, and it takes
 * no room: draw it over the content (in a Box) so nothing below it moves.
 */
@Composable
fun SyncBar(visible: Boolean, modifier: Modifier = Modifier, tag: String = "sync-bar") {
  AnimatedVisibility(visible, modifier, enter = fadeIn(), exit = fadeOut()) {
    LinearProgressIndicator(
      modifier = Modifier.fillMaxWidth().height(2.dp).testTag(tag).semantics { contentDescription = "Loading" },
      color = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
      trackColor = Color.Transparent,
      gapSize = 0.dp,
    )
  }
}
