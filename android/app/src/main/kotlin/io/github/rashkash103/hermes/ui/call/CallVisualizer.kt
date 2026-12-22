package io.github.rashkash103.hermes.ui.call

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.voice.CallPhase
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/** How many bars ring the shape. */
private const val BARS = 56

/**
 * The call's visualizer: a ring of bars round a slowly turning cookie, with [content] (the turtle)
 * in the middle. The bars follow [level], whoever is talking: the user in the primary colour while
 * Hermes listens, Hermes in the tertiary one while it speaks. While Hermes works, a wave travels
 * round the ring instead; before and after the call, it barely breathes.
 *
 * [still] fixes the clock at that many seconds, for previews; otherwise it runs with the frames.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CallVisualizer(phase: CallPhase, level: Float, modifier: Modifier = Modifier, size: Dp = 300.dp, still: Float? = null, content: @Composable () -> Unit) {
  val voice = phase == CallPhase.Hearing || phase == CallPhase.Speaking || phase == CallPhase.Listening
  val smooth by animateFloatAsState(
    if (voice) level.coerceIn(0f, 1f) else 0f,
    spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
    label = "level",
  )
  val scheme = MaterialTheme.colorScheme
  val tint by animateColorAsState(
    when (phase) {
      CallPhase.Speaking -> scheme.tertiary
      CallPhase.Thinking -> scheme.secondary
      CallPhase.Connecting, CallPhase.Ended -> scheme.outlineVariant
      else -> scheme.primary
    },
    tween(400),
    label = "tint",
  )
  val shapeTint by animateColorAsState(
    if (phase == CallPhase.Speaking) scheme.tertiaryContainer else scheme.primaryContainer,
    tween(400),
    label = "shape",
  )
  // One clock for the bars and the cookie's turn; the turn speeds up with the voice.
  var t by remember { mutableFloatStateOf(still ?: 0f) }
  var spin by remember { mutableFloatStateOf((still ?: 0f) * 10f) }
  val current by rememberUpdatedState(smooth)
  if (still == null) {
    LaunchedEffect(Unit) {
      var last = withFrameNanos { it }
      while (true) {
        withFrameNanos { now ->
          val dt = ((now - last) / 1e9f).coerceAtMost(0.1f)
          last = now
          t += dt
          spin += dt * (8f + 70f * current)
        }
      }
    }
  }
  val thinking = phase == CallPhase.Thinking
  Box(modifier.size(size).testTag("call-visualizer"), contentAlignment = Alignment.Center) {
    Canvas(Modifier.size(size)) {
      val center = Offset(this.size.width / 2, this.size.height / 2)
      val inner = this.size.minDimension * 0.375f
      val reach = this.size.minDimension * 0.12f
      val stroke = this.size.minDimension * 0.0125f
      for (i in 0 until BARS) {
        val angle = 2 * PI * i / BARS - PI / 2
        val amp = when {
          thinking -> 0.07 + 0.5 * ((cos(angle - t * 2.4) + 1) / 2).pow(4)
          voice -> {
            // Neighbouring bars move together, like a spectrum, never all in step.
            val wobble = 0.5 + 0.5 * sin(t * 5.3 + i * 0.9) * cos(t * 3.1 + i * 0.37)
            0.05 + 0.02 * sin(t * 1.6 + i * 0.3) + smooth * (0.3 + 0.7 * wobble)
          }
          else -> 0.04 + 0.015 * sin(t * 1.2 + i * 0.25)
        }.coerceIn(0.0, 1.0).toFloat()
        val dir = Offset(cos(angle).toFloat(), sin(angle).toFloat())
        drawLine(
          color = tint.copy(alpha = 0.35f + 0.65f * amp),
          start = center + dir * inner,
          end = center + dir * (inner + reach * amp + stroke),
          strokeWidth = stroke,
          cap = StrokeCap.Round,
        )
      }
    }
    Box(
      Modifier.size(size * 0.66f)
        .graphicsLayer {
          rotationZ = spin
          val swell = 1f + 0.12f * smooth
          scaleX = swell
          scaleY = swell
        }
        .clip(MaterialShapes.Cookie9Sided.toShape())
        .background(shapeTint),
    )
    content()
  }
}
