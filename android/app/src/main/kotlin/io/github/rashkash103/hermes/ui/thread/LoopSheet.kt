package io.github.rashkash103.hermes.ui.thread

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.LoopCommand

/**
 * Repeat on a loop: what Hermes does each time, how often, and when it stops, sent as /loop.
 * A loop started here replaces one the thread already runs, as Hermes does.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoopSheet(replacing: Boolean, onStart: (String) -> Unit, onDismiss: () -> Unit) {
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    modifier = Modifier.testTag("loop-sheet"),
  ) {
    LoopForm(replacing, onStart = { onStart(it); onDismiss() })
  }
}

/** The sheet's content, apart so a preview can draw it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LoopForm(
  replacing: Boolean,
  onStart: (String) -> Unit,
  initialPrompt: String = "",
  initialEvery: String? = "15m",
  initialStop: String = "default",
) {
  var prompt by rememberSaveable { mutableStateOf(initialPrompt) }
  var every by rememberSaveable { mutableStateOf(initialEvery) }
  var stop by rememberSaveable { mutableStateOf(initialStop) }
  var times by rememberSaveable { mutableIntStateOf(5) }
  var until by rememberSaveable { mutableStateOf("") }
  var later by rememberSaveable { mutableStateOf(false) }
  val command = LoopCommand(
    prompt,
    every,
    when (stop) {
      "times" -> LoopCommand.Stop.Times(times)
      "until" -> LoopCommand.Stop.Until(until)
      "never" -> LoopCommand.Stop.Never
      else -> LoopCommand.Stop.Default
    },
    later,
  )
  val dim = MaterialTheme.colorScheme.onSurfaceVariant
  Column(
    Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Icon(painterResource(R.drawable.ic_repeat), null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
      Text("Repeat on a loop", style = MaterialTheme.typography.titleLarge)
    }
    Text(
      "Hermes runs this in the thread again and again, with what it learned each time." +
        if (replacing) " It replaces the loop running now." else "",
      style = MaterialTheme.typography.bodyMedium,
      color = dim,
    )
    OutlinedTextField(
      value = prompt,
      onValueChange = { prompt = it },
      label = { Text("Each time, Hermes should") },
      placeholder = { Text("Check the build and tell me if it broke") },
      minLines = 2,
      keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
      modifier = Modifier.fillMaxWidth().testTag("loop-prompt"),
    )

    Text("How often", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      FilterChip(selected = every == null, onClick = { every = null }, label = { Text("Hermes decides") }, modifier = Modifier.testTag("loop-every-self"))
      LoopCommand.EVERY.forEach { e ->
        FilterChip(selected = every == e, onClick = { every = e }, label = { Text(LoopCommand.spoken(e)) }, modifier = Modifier.testTag("loop-every-$e"))
      }
    }
    if (every == null) Text("Hermes picks when to run again, from what it finds.", style = MaterialTheme.typography.bodySmall, color = dim)

    Text("Stop", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      listOf("default" to "After 100 runs", "times" to "After a number of runs", "until" to "When something happens", "never" to "Never").forEach { (k, label) ->
        FilterChip(selected = stop == k, onClick = { stop = k }, label = { Text(label) }, modifier = Modifier.testTag("loop-stop-$k"))
      }
    }
    AnimatedVisibility(stop == "times") {
      OutlinedTextField(
        value = times.toString(),
        onValueChange = { v -> v.filter(Char::isDigit).take(4).toIntOrNull()?.let { times = it } ?: run { if (v.isEmpty()) times = 0 } },
        label = { Text("Runs") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth().testTag("loop-times"),
      )
    }
    AnimatedVisibility(stop == "until") {
      OutlinedTextField(
        value = until,
        onValueChange = { until = it },
        label = { Text("Stop when") },
        placeholder = { Text("the build passes") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("loop-until"),
      )
    }
    if (stop == "never") Text("It runs until you stop it from the thread.", style = MaterialTheme.typography.bodySmall, color = dim)

    Row(verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        Text("Wait before the first run", style = MaterialTheme.typography.bodyLarge)
        Text("Otherwise it runs once now.", style = MaterialTheme.typography.bodySmall, color = dim)
      }
      Switch(checked = later, onCheckedChange = { later = it }, modifier = Modifier.testTag("loop-later"))
    }

    // Nothing to fix until there's something to read: an empty "Stop when" isn't a mistake yet.
    val problem = command.problem.takeIf { prompt.isNotBlank() && (stop != "until" || until.isNotBlank()) }
    problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    Button(
      onClick = { command.text?.let(onStart) },
      enabled = command.text != null,
      modifier = Modifier.align(Alignment.End).testTag("loop-start"),
    ) { Text("Start loop") }
  }
}
