package io.github.rashkash103.hermes.ui.progress

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.Tracker
import io.github.rashkash103.hermes.data.Tracker.Status
import io.github.rashkash103.hermes.data.Tracker.StepState
import kotlin.math.roundToInt

/** The colours a tracker wears: amber while it waits on the user or is paused, else the primary's. */
@Immutable
data class TrackerColors(val container: Color, val content: Color, val accent: Color, val track: Color)

@Composable
fun trackerColors(status: Status): TrackerColors {
  val c = MaterialTheme.colorScheme
  val dark = c.surface.luminance() < 0.5f
  val target = when (status) {
    Status.Waiting, Status.Paused ->
      if (dark) TrackerColors(Color(0xFF5F4100), Color(0xFFFFDEA6), Color(0xFFF8BD49), Color(0xFF3F2E00))
      else TrackerColors(Color(0xFFFFDEA6), Color(0xFF5B4300), Color(0xFF7D5800), Color(0xFFF3D9A6))
    Status.Failed, Status.Cancelled -> TrackerColors(c.errorContainer, c.onErrorContainer, c.error, c.surfaceContainerHighest)
    else -> TrackerColors(c.primaryContainer, c.onPrimaryContainer, c.primary, c.surfaceContainerHighest)
  }
  val container by animateColorAsState(target.container, label = "tracker-container")
  val accent by animateColorAsState(target.accent, label = "tracker-accent")
  return target.copy(container = container, accent = accent)
}

/** "Step 2 of 4 · Make the change", the note when there's one and it's waiting, or the status. */
internal fun trackerLine(t: Tracker): String = when {
  t.status == Status.Waiting && t.note != null -> t.note
  t.status.concluded -> listOfNotNull(t.status.label, t.note).joinToString(" · ")
  else -> listOfNotNull(t.position, t.current?.label ?: t.note).joinToString(" · ").ifEmpty { t.status.label }
}

/**
 * The tracker that floats over a thread's composer: its title, where it's at and a wavy bar. Amber
 * while Hermes waits on the user. Tap to see the steps.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ProgressDock(tracker: Tracker, pinned: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
  val colors = trackerColors(tracker.status)
  val fraction by animateFloatAsState(tracker.fraction, label = "tracker-fraction")
  Surface(
    color = colors.container,
    contentColor = colors.content,
    shape = MaterialTheme.shapes.extraLarge,
    shadowElevation = 3.dp,
    modifier = modifier
      .fillMaxWidth()
      .clickable(role = Role.Button, onClickLabel = "Show the steps", onClick = onClick)
      .testTag("progress-dock"),
  ) {
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        StatusBadge(tracker.status, colors)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
          Text(tracker.title, style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
          Text(trackerLine(tracker), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("progress-line"))
        }
        if (pinned) {
          Icon(painterResource(R.drawable.ic_keep), contentDescription = "Pinned", modifier = Modifier.padding(start = 8.dp).size(18.dp))
        }
        Text(
          "${(fraction * 100).roundToInt()}%",
          style = MaterialTheme.typography.labelLarge,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.padding(start = 8.dp),
        )
      }
      Spacer(Modifier.height(10.dp))
      LinearWavyProgressIndicator(
        progress = { fraction },
        color = colors.accent,
        trackColor = colors.track,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "${tracker.title}: ${(fraction * 100).roundToInt()}%" },
      )
    }
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StatusBadge(status: Status, colors: TrackerColors) {
  val (shape, icon) = when (status) {
    Status.Running -> MaterialShapes.SoftBurst to R.drawable.ic_checklist
    Status.Waiting -> MaterialShapes.Cookie6Sided to R.drawable.ic_hourglass
    Status.Paused -> MaterialShapes.Square to R.drawable.ic_pause
    Status.Done -> MaterialShapes.Cookie9Sided to R.drawable.ic_check
    Status.Cancelled -> MaterialShapes.Circle to R.drawable.ic_close
    Status.Failed -> MaterialShapes.Circle to R.drawable.ic_error
  }
  Box(Modifier.size(32.dp).background(colors.accent, shape.toShape()), contentAlignment = Alignment.Center) {
    Icon(painterResource(icon), contentDescription = status.label, tint = colors.container, modifier = Modifier.size(18.dp))
  }
}

/** The steps, the note, and pinning: what a tap on the dock or a pinned card opens. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ProgressSheet(
  tracker: Tracker,
  pinned: Boolean,
  onPin: (Boolean) -> Unit,
  onClose: () -> Unit,
  onHide: (() -> Unit)? = null,
  onOpenThread: (() -> Unit)? = null,
) {
  ModalBottomSheet(onDismissRequest = onClose, modifier = Modifier.testTag("progress-sheet")) {
    ProgressDetail(tracker, pinned, onPin, onHide, onOpenThread)
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ProgressDetail(
  tracker: Tracker,
  pinned: Boolean,
  onPin: (Boolean) -> Unit,
  onHide: (() -> Unit)? = null,
  onOpenThread: (() -> Unit)? = null,
) {
  val colors = trackerColors(tracker.status)
  Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp).verticalScroll(rememberScrollState())) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      StatusBadge(tracker.status, colors)
      Spacer(Modifier.width(12.dp))
      Column(Modifier.weight(1f)) {
        Text(tracker.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Text(listOfNotNull(tracker.status.label, tracker.position).joinToString(" · "), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
    Spacer(Modifier.height(16.dp))
    LinearWavyProgressIndicator(progress = { tracker.fraction }, color = colors.accent, modifier = Modifier.fillMaxWidth())
    tracker.note?.let { note ->
      Surface(color = colors.container, contentColor = colors.content, shape = MaterialTheme.shapes.large, modifier = Modifier.padding(top = 16.dp).fillMaxWidth()) {
        Text(note, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp).testTag("progress-note"))
      }
    }
    if (tracker.steps.isNotEmpty()) {
      Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        tracker.steps.forEachIndexed { i, step -> StepRow(step, i, tracker.steps.size, colors) }
      }
    }
    Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      FilledTonalButton(onClick = { onPin(!pinned) }, modifier = Modifier.testTag("progress-pin")) {
        Icon(painterResource(if (pinned) R.drawable.ic_keep_off else R.drawable.ic_keep), contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(if (pinned) "Unpin" else "Pin")
      }
      onHide?.let { OutlinedButton(onClick = it, modifier = Modifier.testTag("progress-hide")) { Text("Hide for now") } }
      onOpenThread?.let { OutlinedButton(onClick = it) { Text("Open thread") } }
    }
    if (!pinned) {
      Text(
        "Pinned, it shows on your thread list and lock screen on this phone and your others.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp),
      )
    }
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StepRow(step: Tracker.Step, index: Int, count: Int, colors: TrackerColors) {
  val c = MaterialTheme.colorScheme
  val shape = when {
    count == 1 -> MaterialTheme.shapes.large
    index == 0 -> MaterialTheme.shapes.large.copy(bottomStart = MaterialTheme.shapes.extraSmall.bottomStart, bottomEnd = MaterialTheme.shapes.extraSmall.bottomEnd)
    index == count - 1 -> MaterialTheme.shapes.large.copy(topStart = MaterialTheme.shapes.extraSmall.topStart, topEnd = MaterialTheme.shapes.extraSmall.topEnd)
    else -> MaterialTheme.shapes.extraSmall
  }
  val active = step.state == StepState.Active
  Surface(color = if (active) colors.container else c.surfaceContainer, contentColor = if (active) colors.content else c.onSurface, shape = shape, modifier = Modifier.fillMaxWidth().testTag("progress-step")) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      val (icon, tint) = when (step.state) {
        StepState.Done -> R.drawable.ic_check_circle to colors.accent
        StepState.Active -> R.drawable.ic_progress_activity to colors.accent
        StepState.Pending -> R.drawable.ic_radio_button_unchecked to c.outline
        StepState.Skipped -> R.drawable.ic_radio_button_unchecked to c.outlineVariant
        StepState.Failed -> R.drawable.ic_error to c.error
      }
      Icon(painterResource(icon), contentDescription = step.state.wire, tint = tint, modifier = Modifier.size(20.dp))
      Spacer(Modifier.width(12.dp))
      Text(
        step.label,
        style = if (active) MaterialTheme.typography.bodyLargeEmphasized else MaterialTheme.typography.bodyLarge,
        textDecoration = if (step.state == StepState.Skipped) TextDecoration.LineThrough else null,
        color = if (step.state == StepState.Skipped) c.onSurfaceVariant else androidx.compose.ui.graphics.Color.Unspecified,
      )
    }
  }
}

/** A pinned tracker on the thread list: compact, tap for its sheet. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TrackerCard(tracker: Tracker, onClick: () -> Unit, modifier: Modifier = Modifier) {
  val colors = trackerColors(tracker.status)
  Surface(
    color = colors.container,
    contentColor = colors.content,
    shape = MaterialTheme.shapes.extraLarge,
    modifier = modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Show the steps", onClick = onClick).testTag("tracker-card"),
  ) {
    Column(Modifier.padding(16.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        StatusBadge(tracker.status, colors)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
          Text(tracker.title, style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
          Text(trackerLine(tracker), style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text("${(tracker.fraction * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
      }
      Spacer(Modifier.height(10.dp))
      LinearWavyProgressIndicator(progress = { tracker.fraction }, color = colors.accent, trackColor = colors.track, modifier = Modifier.fillMaxWidth())
    }
  }
}

/** A tracker Hermes concluded, in the transcript where it did: "Ship the fix · Done · 4 of 4 steps". */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ProgressConclusionCard(c: io.github.rashkash103.hermes.data.ProgressConclusion, modifier: Modifier = Modifier) {
  val colors = trackerColors(c.status)
  Surface(color = colors.container, contentColor = colors.content, shape = MaterialTheme.shapes.extraLarge, modifier = modifier.fillMaxWidth().testTag("progress-conclusion")) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      StatusBadge(c.status, colors)
      Spacer(Modifier.width(12.dp))
      Column(Modifier.weight(1f)) {
        Text(c.title, style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val steps = if (c.total != null && c.total > 0) "${c.done ?: 0} of ${c.total} steps" else null
        Text(listOfNotNull(c.status.label, steps, c.note).joinToString(" · "), style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
      }
    }
  }
}
