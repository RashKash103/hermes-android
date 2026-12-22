package io.github.rashkash103.hermes.ui.jobs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.Arrival

/** Where the place for a new arrival stands: not asked yet, being read, read, or why it couldn't be. */
sealed interface Here {
  data object Unknown : Here
  data object Locating : Here
  data class Found(val lat: Double, val lon: Double, val accuracyM: Int?) : Here
  data class Failed(val why: String) : Here
}

/** What the arrivals section does. */
class ArrivalActions(
  val onAdd: () -> Unit = {},
  val onEnabled: (Arrival, Boolean) -> Unit = { _, _ -> },
  val onRemove: (Arrival) -> Unit = {},
  /** Asks for location all the time, so arrivals work with the app closed. */
  val onAllowAlways: () -> Unit = {},
)

/**
 * "When you arrive": routines the phone runs on reaching a place, sending their prompt to Main.
 * The places stay on the phone; only the prompts go to Hermes.
 */
@Composable
internal fun ArrivalsSection(arrivals: List<Arrival>, watchesClosed: Boolean, canSend: Boolean, actions: ArrivalActions, modifier: Modifier = Modifier) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = modifier.testTag("arrivals")) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
      Text(
        "When you arrive",
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
      )
      FilledTonalButton(onClick = actions.onAdd, enabled = canSend, modifier = Modifier.testTag("arrival-add")) {
        Icon(painterResource(R.drawable.ic_location), null, Modifier.size(18.dp))
        Text("Add a place", Modifier.padding(start = 8.dp))
      }
    }
    Text(
      when {
        !canSend -> "Open your Main thread once first: arrivals send their prompt there."
        arrivals.isEmpty() -> "Have Hermes do something when you get somewhere: \"I'm home, what's left for today?\". The place stays on this phone."
        else -> "Each sends its prompt to Main when you get there, at most once an hour. The places stay on this phone."
      },
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(horizontal = 4.dp),
    )
    if (arrivals.any { it.enabled } && !watchesClosed) {
      Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
          Text(
            "Arrivals only work while the app is open until you allow location all the time.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.weight(1f),
          )
          TextButton(onClick = actions.onAllowAlways, modifier = Modifier.testTag("arrival-allow-always")) { Text("Allow") }
        }
      }
    }
    arrivals.forEach { a -> ArrivalCard(a, actions) }
  }
}

@Composable
private fun ArrivalCard(a: Arrival, actions: ArrivalActions) {
  var removing by rememberSaveable(a.id) { mutableStateOf(false) }
  if (removing) {
    androidx.compose.material3.AlertDialog(
      onDismissRequest = { removing = false },
      title = { Text("Remove ${a.name}?") },
      text = { Text("The phone stops watching for it, and forgets the place.") },
      confirmButton = { TextButton(onClick = { removing = false; actions.onRemove(a) }, modifier = Modifier.testTag("arrival-remove-confirm")) { Text("Remove") } },
      dismissButton = { TextButton(onClick = { removing = false }) { Text("Cancel") } },
    )
  }
  Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().testTag("arrival-${a.id}")) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp)) {
      Icon(painterResource(R.drawable.ic_location), null, tint = MaterialTheme.colorScheme.primary)
      Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("${a.name} · within ${a.radiusM} m", style = MaterialTheme.typography.titleSmall)
        Text(a.prompt, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
      }
      Switch(checked = a.enabled, onCheckedChange = { actions.onEnabled(a, it) }, modifier = Modifier.testTag("arrival-enabled-${a.id}"))
      IconButton(onClick = { removing = true }, modifier = Modifier.testTag("arrival-remove-${a.id}")) {
        Icon(painterResource(R.drawable.ic_delete), "Remove ${a.name}")
      }
    }
  }
}

/** A new arrival: a name, the prompt, how near counts, and the place, read from where the phone is. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArrivalSheet(here: Here, onLocate: () -> Unit, onSave: (String, Int, String) -> Unit, onDismiss: () -> Unit) {
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    ArrivalForm(here, onLocate, onSave)
  }
}

@Composable
internal fun ArrivalForm(here: Here, onLocate: () -> Unit, onSave: (String, Int, String) -> Unit, startName: String = "", startPrompt: String = "") {
  var name by rememberSaveable { mutableStateOf(startName) }
  var prompt by rememberSaveable { mutableStateOf(startPrompt) }
  var radius by rememberSaveable { mutableIntStateOf(Arrival.RADII[1]) }
  Column(
    verticalArrangement = Arrangement.spacedBy(16.dp),
    modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 24.dp).testTag("arrival-sheet"),
  ) {
    Text("When you arrive", style = MaterialTheme.typography.headlineSmall)
    OutlinedTextField(name, { name = it.take(40) }, label = { Text("Place") }, placeholder = { Text("Home") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("arrival-name"))
    OutlinedTextField(
      prompt,
      { prompt = it.take(Arrival.MAX_PROMPT) },
      label = { Text("Hermes should") },
      placeholder = { Text("Tell me what's left for today") },
      minLines = 2,
      modifier = Modifier.fillMaxWidth().testTag("arrival-prompt"),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      Text("Within", style = MaterialTheme.typography.labelLarge)
      Arrival.RADII.forEach { r ->
        FilterChip(selected = radius == r, onClick = { radius = r }, label = { Text("$r m") }, modifier = Modifier.testTag("arrival-radius-$r"))
      }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      OutlinedButton(onClick = onLocate, enabled = here != Here.Locating, modifier = Modifier.testTag("arrival-locate")) {
        Icon(painterResource(R.drawable.ic_location), null, Modifier.size(18.dp))
        Text(if (here is Here.Found) "Read again" else "Use where I am now", Modifier.padding(start = 8.dp))
      }
      Text(
        when (here) {
          Here.Unknown -> "The place is where the phone is now."
          Here.Locating -> "Finding where you are…"
          is Here.Found -> "Got it" + (here.accuracyM?.let { ", to about $it m" } ?: "") + "."
          is Here.Failed -> here.why
        },
        style = MaterialTheme.typography.bodyMedium,
        color = if (here is Here.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.weight(1f),
      )
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
      Button(
        onClick = { onSave(name, radius, prompt) },
        enabled = here is Here.Found && name.isNotBlank() && prompt.isNotBlank(),
        modifier = Modifier.testTag("arrival-save"),
      ) { Text("Save") }
    }
  }
}
