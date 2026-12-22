package io.github.rashkash103.hermes.ui.thread

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.data.Compression
import io.github.rashkash103.hermes.ui.mascot.StompingTurtle
import io.github.rashkash103.hermes.ui.mascot.KickingTurtle
import io.github.rashkash103.hermes.ui.mascot.Turtle
import io.github.rashkash103.hermes.ui.mascot.TurtleMood
import java.text.NumberFormat
import kotlin.math.roundToInt

/** Which of the two the user is about to do. */
enum class ChoreKind { Compress, Reset }

/** Asks before compressing the thread or starting it over. */
@Composable
fun ConfirmChoreDialog(kind: ChoreKind, onConfirm: () -> Unit, onDismiss: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(if (kind == ChoreKind.Compress) "Compress this thread?" else "Start this thread over?") },
    text = {
      Text(
        if (kind == ChoreKind.Compress) {
          "Hermes replaces the older messages with a summary, so the thread takes up less of the model's context. It can take a minute."
        } else {
          "Hermes forgets this conversation and the thread starts empty. This can't be undone."
        },
      )
    },
    confirmButton = {
      TextButton(onClick = onConfirm, modifier = Modifier.testTag("chore-confirm")) {
        Text(if (kind == ChoreKind.Compress) "Compress" else "Start over")
      }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

/**
 * Compressing or starting over, with the turtle at it: it stomps a stack of papers flat, or kicks
 * a page into a pit. Once Hermes is done, the sizes before and after, or what went wrong. It can
 * be closed only then.
 */
@Composable
fun ThreadChoreDialog(chore: ThreadChore, onClose: () -> Unit) {
  val running = chore is ThreadChore.Compressing || chore is ThreadChore.Resetting
  AlertDialog(
    onDismissRequest = { if (!running) onClose() },
    title = {
      Text(
        when (chore) {
          ThreadChore.Compressing -> "Compressing…"
          is ThreadChore.Compressed -> if (chore.result.changed) "Compressed" else "Nothing to compress"
          ThreadChore.Resetting -> "Starting over…"
          ThreadChore.Reset -> "A fresh start"
          is ThreadChore.Failed -> if (chore.compress) "Couldn't compress" else "Couldn't start over"
        },
        modifier = Modifier.fillMaxWidth(),
        textAlign = TextAlign.Center,
      )
    },
    text = {
      Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        when (chore) {
          ThreadChore.Compressing, is ThreadChore.Compressed -> StompingTurtle(
            done = chore is ThreadChore.Compressed,
            contentDescription = "The turtle stomping a stack of papers flat",
          )
          ThreadChore.Resetting, ThreadChore.Reset -> KickingTurtle(
            done = chore == ThreadChore.Reset,
            contentDescription = "The turtle shouting, then kicking a page into a pit",
          )
          is ThreadChore.Failed -> Turtle(TurtleMood.Worried, size = 96.dp)
        }
        when (chore) {
          ThreadChore.Compressing -> Centered("Hermes is summarizing the older messages.")
          is ThreadChore.Compressed -> CompressionResult(chore.result)
          ThreadChore.Resetting -> Centered("Hermes is clearing this thread's conversation.")
          ThreadChore.Reset -> Centered("This thread's conversation starts empty.")
          is ThreadChore.Failed -> Centered(chore.message)
        }
      }
    },
    confirmButton = {
      if (!running) {
        TextButton(onClick = onClose, modifier = Modifier.testTag("chore-done")) { Text("Done") }
      }
    },
  )
}

@Composable
private fun Centered(text: String) {
  Text(text, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
}

/** The context Hermes sends the model, before and after, in tokens; then Hermes' own words. */
@Composable
private fun CompressionResult(c: Compression) {
  Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
    if (c.before != null && c.after != null) {
      Row(
        Modifier.fillMaxWidth().testTag("compression-sizes"),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Size("Before", c.before, struck = c.changed && c.after < c.before)
        if (c.after != c.before) {
          Text("→", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          Size("After", c.after, emphasized = true)
        }
      }
      if (c.changed && c.before > 0 && c.after < c.before) {
        val smaller = ((c.before - c.after) * 100.0 / c.before).roundToInt()
        Text(
          "$smaller% smaller",
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.primary,
        )
      }
    }
    Centered(c.headline)
    c.note?.let {
      Text(
        it,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
      )
    }
  }
}

@Composable
private fun Size(label: String, tokens: Long, struck: Boolean = false, emphasized: Boolean = false) {
  Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 4.dp)) {
    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(
      "~" + NumberFormat.getIntegerInstance().format(tokens),
      style = if (emphasized) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge,
      color = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
      textDecoration = if (struck) TextDecoration.LineThrough else null,
    )
    Text("tokens", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}
