package io.github.rashkash103.hermes.ui.threads

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.InboxItem
import io.github.rashkash103.hermes.ui.theme.CodeStyle

/** What an inbox row is called, by prompt kind. */
internal fun inboxHeadline(kind: String): String = when {
  kind == "approval" -> "Approve a command"
  kind == "clarify" -> "Hermes has a question"
  kind == "sudo" -> "Hermes needs a sudo password"
  kind == "secret" -> "Hermes needs a secret"
  kind.startsWith("vault.") -> "Hermes needs your vault"
  else -> "Hermes is waiting for you"
}

private fun inboxIcon(kind: String): Int = when {
  kind == "approval" -> R.drawable.ic_shield
  kind == "clarify" -> R.drawable.ic_help
  kind.startsWith("vault.") -> R.drawable.ic_lock
  else -> R.drawable.ic_key
}

/** The prompts waiting for the user, above the threads. Each opens its thread. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun InboxSection(
  items: List<InboxItem>,
  onOpen: (InboxItem) -> Unit,
  modifier: Modifier = Modifier,
  memory: Int = 0,
  onOpenMemory: () -> Unit = {},
  /** Progress trackers Hermes paused to wait on the user. */
  trackers: List<io.github.rashkash103.hermes.data.Tracker> = emptyList(),
  onOpenTracker: (io.github.rashkash103.hermes.data.Tracker) -> Unit = {},
) {
  // A tinted panel of its own, so what follows (Main, Routines) doesn't read as part of it.
  Surface(
    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.4f),
    shape = MaterialTheme.shapes.extraLarge,
    modifier = modifier.testTag("inbox"),
  ) {
    Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 2.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          "Needs you",
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.tertiary,
          modifier = Modifier.weight(1f).semantics { heading() },
        )
        // Waiting on you: the turtle looks up with a "!".
        io.github.rashkash103.hermes.ui.mascot.Turtle(io.github.rashkash103.hermes.ui.mascot.TurtleMood.Alert, size = 48.dp)
      }
      val rows = items.size + trackers.size + if (memory > 0) 1 else 0
      items.forEachIndexed { index, item -> InboxRow(item, segmentShape(index, rows), onClick = { onOpen(item) }) }
      trackers.forEachIndexed { index, t -> TrackerRow(t, segmentShape(items.size + index, rows), onClick = { onOpenTracker(t) }) }
      if (memory > 0) MemoryRow(memory, segmentShape(rows - 1, rows), onOpenMemory)
    }
  }
}

/** The memory writes waiting for review: one row, which opens them. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MemoryRow(count: Int, shape: androidx.compose.ui.graphics.Shape, onClick: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  Surface(
    color = colors.tertiaryContainer,
    contentColor = colors.onTertiaryContainer,
    shape = shape,
    modifier = Modifier
      .fillMaxWidth()
      .clickable(role = Role.Button, onClickLabel = "Review", onClick = onClick)
      .testTag("inbox-memory"),
  ) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
      Box(
        Modifier.size(40.dp).background(colors.tertiary, MaterialShapes.Cookie6Sided.toShape()),
        contentAlignment = Alignment.Center,
      ) {
        Icon(painterResource(R.drawable.ic_neurology), contentDescription = null, tint = colors.onTertiary, modifier = Modifier.size(20.dp))
      }
      Spacer(Modifier.size(16.dp))
      Column(Modifier.weight(1f)) {
        Text(memoryHeadline(count), style = MaterialTheme.typography.titleSmallEmphasized)
        Text("Review before it goes into Hermes' memory", style = MaterialTheme.typography.labelMedium)
      }
      Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, modifier = Modifier.padding(start = 8.dp).size(20.dp))
    }
  }
}

/** A tracker Hermes paused on the user: amber, like its dock in the thread. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TrackerRow(t: io.github.rashkash103.hermes.data.Tracker, shape: androidx.compose.ui.graphics.Shape, onClick: () -> Unit) {
  val colors = io.github.rashkash103.hermes.ui.progress.trackerColors(t.status)
  Surface(
    color = colors.container,
    contentColor = colors.content,
    shape = shape,
    modifier = Modifier
      .fillMaxWidth()
      .clickable(role = Role.Button, onClickLabel = "Open the thread", onClick = onClick)
      .testTag("inbox-progress-${t.ref}"),
  ) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
      Box(
        Modifier.size(40.dp).background(colors.accent, MaterialShapes.Cookie6Sided.toShape()),
        contentAlignment = Alignment.Center,
      ) {
        Icon(painterResource(R.drawable.ic_hourglass), contentDescription = null, tint = colors.container, modifier = Modifier.size(20.dp))
      }
      Spacer(Modifier.size(16.dp))
      Column(Modifier.weight(1f)) {
        Text(t.title, style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Text(t.note ?: "Hermes is waiting on you to go on", style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
      }
      Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, modifier = Modifier.padding(start = 8.dp).size(20.dp))
    }
  }
}

internal fun memoryHeadline(count: Int) =
  if (count == 1) "Hermes wants to remember something" else "Hermes wants to remember $count things"

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun InboxRow(item: InboxItem, shape: androidx.compose.ui.graphics.Shape, onClick: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  Surface(
    color = colors.tertiaryContainer,
    contentColor = colors.onTertiaryContainer,
    shape = shape,
    modifier = Modifier
      .fillMaxWidth()
      .clickable(role = Role.Button, onClickLabel = "Open the thread", onClick = onClick)
      .testTag("inbox-${item.id}"),
  ) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
      Box(
        Modifier.size(40.dp).background(colors.tertiary, MaterialShapes.Cookie6Sided.toShape()),
        contentAlignment = Alignment.Center,
      ) {
        Icon(painterResource(inboxIcon(item.kind)), contentDescription = null, tint = colors.onTertiary, modifier = Modifier.size(20.dp))
      }
      Spacer(Modifier.size(16.dp))
      Column(Modifier.weight(1f)) {
        Text(inboxHeadline(item.kind), style = MaterialTheme.typography.titleSmallEmphasized)
        item.threadTitle?.let {
          Text(it, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val detail = item.text ?: if (!item.answerable) "Answer it on the desktop for now." else null
        detail?.let {
          Text(
            it,
            style = if (item.kind == "approval") MaterialTheme.typography.bodySmall.merge(CodeStyle) else MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
          )
        }
      }
      Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, modifier = Modifier.padding(start = 8.dp).size(20.dp))
    }
  }
}
