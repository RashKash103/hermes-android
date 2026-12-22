package io.github.rashkash103.hermes.ui.call

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.voice.CallPhase
import io.github.rashkash103.hermes.voice.CallState

/** How much of the thinking shows: its end, which is what Hermes is on now. */
private const val TAIL = 420

/**
 * While Hermes works: what GPT-Live asked it, as a quoted bubble, and Hermes' reasoning as it
 * streams, in a panel whose top fades away so new lines seem to rise out of it, under a shimmering
 * label. [still] fixes the shimmer for previews.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CallThoughts(state: CallState, still: Float?, modifier: Modifier = Modifier) {
  val working = state.phase == CallPhase.Thinking
  Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
    AnimatedVisibility(
      visible = working && state.live && !state.asked.isNullOrBlank(),
      enter = fadeIn(tween(300)) + slideInVertically(spring(dampingRatio = 0.7f)) { -it / 2 } + expandVertically(),
      exit = fadeOut() + shrinkVertically(),
    ) {
      Asked(state.asked.orEmpty())
    }
    AnimatedVisibility(
      visible = working && !state.thinking.isNullOrBlank(),
      enter = fadeIn(tween(400)) + expandVertically(spring(dampingRatio = 0.8f)),
      exit = fadeOut() + shrinkVertically(),
    ) {
      Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.testTag("call-thinking"),
      ) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp).animateContentSize(spring(dampingRatio = 0.9f))) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            LoadingIndicator(Modifier.size(22.dp))
            Shimmering("Hermes is thinking", still, Modifier.padding(start = 8.dp))
          }
          val text = state.thinking.orEmpty().trim()
          Text(
            if (text.length > TAIL) "…" + text.takeLast(TAIL).substringAfter(' ') else text,
            style = MaterialTheme.typography.bodyMedium,
            fontStyle = FontStyle.Italic,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 5,
            overflow = TextOverflow.Clip,
            modifier = Modifier.padding(top = 8.dp).heightIn(max = 112.dp).fadeTop(),
          )
        }
      }
    }
  }
}

/** GPT-Live's hand-off to Hermes, as a quote: a bar in the tertiary colour, then its words. */
@Composable
private fun Asked(text: String) {
  Surface(
    shape = RoundedCornerShape(topStart = 6.dp, topEnd = 20.dp, bottomEnd = 20.dp, bottomStart = 20.dp),
    color = MaterialTheme.colorScheme.tertiaryContainer,
    modifier = Modifier.testTag("call-asked"),
  ) {
    Row(Modifier.padding(start = 12.dp, end = 16.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
      androidx.compose.foundation.layout.Box(
        Modifier.width(3.dp).heightIn(min = 32.dp).background(MaterialTheme.colorScheme.tertiary, RoundedCornerShape(2.dp)),
      )
      Column(Modifier.padding(start = 10.dp)) {
        Text("Asked Hermes", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
        Text(
          text,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onTertiaryContainer,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

/** A label with light sweeping across it, as Hermes' own "thinking" lines do. */
@Composable
private fun Shimmering(text: String, still: Float?, modifier: Modifier = Modifier) {
  val base = MaterialTheme.colorScheme.primary
  val shine = MaterialTheme.colorScheme.tertiary
  val sweep = if (still != null) {
    still % 1f
  } else {
    val moving by rememberInfiniteTransition(label = "shimmer").animateFloat(
      0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart), label = "sweep",
    )
    moving
  }
  Text(
    text,
    style = MaterialTheme.typography.labelLarge.copy(
      brush = Brush.linearGradient(
        0f to base, (sweep - 0.15f).coerceIn(0f, 1f) to base, sweep to shine, (sweep + 0.15f).coerceIn(0f, 1f) to base, 1f to base,
        start = androidx.compose.ui.geometry.Offset.Zero,
        end = androidx.compose.ui.geometry.Offset(420f, 0f),
      ),
    ),
    modifier = modifier,
  )
}

/** Fades the top of what it draws to nothing, so older lines dissolve as new ones push them up. */
private fun Modifier.fadeTop() = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
  .drawWithContent {
    drawContent()
    drawRect(
      Brush.verticalGradient(0f to Color.Transparent, 0.45f to Color.Black, startY = 0f, endY = size.height),
      blendMode = BlendMode.DstIn,
    )
  }
