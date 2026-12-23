package io.github.rashkash103.hermes.ui.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.TaskerStatus
import io.github.rashkash103.hermes.data.TaskerTask

/** Tasker on this phone, and the tasks the user lets Hermes run (docs/tasker.md). */
data class TaskerSettings(val status: TaskerStatus, val tasks: List<TaskerTask>)

class TaskerActions(
  val onAllowRun: () -> Unit = {},
  val onOpenTasker: () -> Unit = {},
  val onAdd: (TaskerTask) -> Unit = {},
  val onRemove: (String) -> Unit = {},
)

@Composable
fun TaskerSection(tasker: TaskerSettings, actions: TaskerActions) {
  Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.testTag("tasker-settings")) {
    Text("Tasker", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    Text(
      withTaskerCode(
        "Hermes can run only the Tasker tasks you add here, with what each does in your words. A task gets Hermes' " +
          "inputs as %hermes_<name>, and can end with this app's \"Answer Hermes\" action to send back a result. " +
          "In Tasker, this app's \"Message Hermes\" action sends Hermes a message, and can wait for its reply in %hermes_reply.",
      ),
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    when (tasker.status) {
      TaskerStatus.NotInstalled -> Note("Tasker isn't installed on this phone.")
      TaskerStatus.NoPermission -> AccessNote("Hermes needs Tasker's permission to run its tasks.", "tasker-allow-run", actions.onAllowRun)
      TaskerStatus.NotEnabled -> AccessNote("Tasker is switched off.", "tasker-open", actions.onOpenTasker, "Open Tasker")
      TaskerStatus.NoExternalAccess -> AccessNote(
        "In Tasker's preferences (Misc), turn on \"Allow External Access\" so Hermes can run its tasks.",
        "tasker-open", actions.onOpenTasker, "Open Tasker",
      )
      TaskerStatus.Ready -> {}
    }
    tasker.tasks.forEach { t ->
      Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("tasker-task")) {
        Column(Modifier.weight(1f)) {
          Text(t.name, style = MaterialTheme.typography.titleSmall)
          if (t.about.isNotBlank()) Text(t.about, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = { actions.onRemove(t.name) }) { Icon(painterResource(R.drawable.ic_close), "Remove ${t.name}") }
      }
    }
    var name by rememberSaveable { mutableStateOf("") }
    var about by rememberSaveable { mutableStateOf("") }
    OutlinedTextField(name, { name = it.take(100) }, Modifier.fillMaxWidth().testTag("tasker-new-name"), label = { Text("Task name, exactly as in Tasker") }, singleLine = true, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences))
    OutlinedTextField(
      about, { about = it.take(500) }, Modifier.fillMaxWidth().testTag("tasker-new-about"),
      label = { Text("What it does, and its inputs") }, placeholder = { Text("Turns the porch light on. Input: minutes") },
      keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences),
    )
    FilledTonalButton(
      enabled = name.isNotBlank() && tasker.tasks.none { it.name == name.trim() },
      onClick = {
        actions.onAdd(TaskerTask(name.trim(), about.trim()))
        name = ""
        about = ""
      },
      modifier = Modifier.testTag("tasker-add"),
    ) {
      Icon(painterResource(R.drawable.ic_add), null)
      Text("Let Hermes run it", Modifier.padding(start = 8.dp))
    }
  }
}

@Composable
private fun Note(text: String) {
  Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
    Text(text, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
  }
}

/** [text] with each Tasker variable in it (%name, %hermes_<name>) set as inline code. */
@Composable
fun withTaskerCode(text: String): androidx.compose.ui.text.AnnotatedString {
  val code = androidx.compose.ui.text.SpanStyle(
    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
    background = MaterialTheme.colorScheme.surfaceContainerHighest,
    color = MaterialTheme.colorScheme.onSurface,
  )
  return androidx.compose.ui.text.buildAnnotatedString {
    var at = 0
    Regex("%[A-Za-z0-9_<>]+").findAll(text).forEach { m ->
      append(text.substring(at, m.range.first))
      withStyle(code) { append("\u2009${m.value}\u2009") }
      at = m.range.last + 1
    }
    append(text.substring(at))
  }
}
