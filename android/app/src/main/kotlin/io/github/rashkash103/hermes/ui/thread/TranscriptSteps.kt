package io.github.rashkash103.hermes.ui.thread

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.ToolStatus
import io.github.rashkash103.hermes.data.TranscriptItem
import io.github.rashkash103.hermes.ui.artifacts.ToolArtifacts
import io.github.rashkash103.hermes.ui.components.TranscriptActions
import io.github.rashkash103.hermes.ui.components.TranscriptRow
import io.github.rashkash103.hermes.ui.components.humanize

/** What the transcript list shows: an item, or a run of the agent's working steps folded into one. */
internal sealed interface TranscriptEntry {
  val key: String

  data class Single(val item: TranscriptItem) : TranscriptEntry {
    override val key: String get() = item.key
  }

  /** Two or more tool calls (and the thinking between them) in a row; [live] while still growing. */
  data class Steps(override val key: String, val items: List<TranscriptItem>, val live: Boolean) : TranscriptEntry {
    val tools: List<TranscriptItem.Tool> get() = items.filterIsInstance<TranscriptItem.Tool>()
  }
}

/**
 * Folds runs of working steps: tool calls and thinking, but not an artifact a tool showed (that
 * is the answer) or anything that needs the person. A run of one stays as it is. The last run is
 * live while the turn [running] goes on.
 */
internal fun groupSteps(items: List<TranscriptItem>, running: Boolean): List<TranscriptEntry> {
  val out = mutableListOf<TranscriptEntry>()
  var run = mutableListOf<TranscriptItem>()
  fun flush(last: Boolean) {
    when {
      run.isEmpty() -> Unit
      run.count { it is TranscriptItem.Tool } < 2 -> run.mapTo(out) { TranscriptEntry.Single(it) }
      else -> out += TranscriptEntry.Steps("steps-" + run.first().key, run, live = last && running)
    }
    run = mutableListOf()
  }
  for (item in items) {
    if (isStep(item)) run += item else {
      flush(last = false)
      out += TranscriptEntry.Single(item)
    }
  }
  flush(last = true)
  return out
}

private fun isStep(item: TranscriptItem): Boolean = when (item) {
  is TranscriptItem.Tool -> ToolArtifacts.of(item, 1) == null && io.github.rashkash103.hermes.ui.artifacts.PreviewCalls.of(item) == null && io.github.rashkash103.hermes.data.ProgressConclusion.of(item) == null
  is TranscriptItem.Thinking -> true
  else -> false
}

/**
 * A folded run of steps: "12 steps", what they were (or, while working, the step running now), and
 * tap to see them all. It starts folded even while the turn runs; a tap opens it and it stays open.
 */
@Composable
internal fun StepsGroup(group: TranscriptEntry.Steps, actions: TranscriptActions, forceOpen: Boolean, modifier: Modifier = Modifier) {
  var chosen by rememberSaveable(group.key) { mutableStateOf(false) }
  val open = forceOpen || chosen
  val colors = MaterialTheme.colorScheme
  val tools = group.tools
  val failed = tools.count { it.status == ToolStatus.Failed }
  val working = tools.any { it.status == ToolStatus.Running || it.status == ToolStatus.Generating }
  Column(modifier.fillMaxWidth().testTag("steps-${group.key}"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Surface(
      onClick = { chosen = !open },
      color = colors.surfaceContainerLow,
      shape = MaterialTheme.shapes.large,
      modifier = Modifier.fillMaxWidth().semantics {
        role = Role.Button
        stateDescription = if (open) "Expanded" else "Collapsed"
      },
    ) {
      Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.ic_terminal), null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f)) {
          Text(
            buildString {
              append("${tools.size} steps")
              if (working) append(" · working") else if (failed > 0) append(" · $failed failed")
            },
            style = MaterialTheme.typography.titleSmall,
            color = if (failed > 0 && !working) colors.error else colors.onSurface,
          )
          val current = tools.lastOrNull { it.status == ToolStatus.Running || it.status == ToolStatus.Generating }
          Text(
            current?.let { "Now: " + humanize(it.name) } ?: stepNames(tools),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        val turn by animateFloatAsState(if (open) 180f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "chevron")
        Icon(painterResource(R.drawable.ic_expand_more), contentDescription = null, modifier = Modifier.rotate(turn))
      }
    }
    AnimatedVisibility(
      open,
      enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
      exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
    ) {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        group.items.forEach { TranscriptRow(it, actions) }
      }
    }
  }
}

/** "Terminal, Web extract, Read file and 4 more": each kind once, in order. */
internal fun stepNames(tools: List<TranscriptItem.Tool>): String {
  val names = tools.map { humanize(it.name) }.distinct()
  val shown = names.take(3)
  return shown.joinToString(", ") + if (names.size > shown.size) " and ${names.size - shown.size} more" else ""
}
