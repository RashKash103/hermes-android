package io.github.rashkash103.hermes.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.SettingsStore
import io.github.rashkash103.hermes.ui.admin.AdminScaffold
import io.github.rashkash103.hermes.ui.mascot.KickingTurtle
import io.github.rashkash103.hermes.ui.mascot.StompingTurtle
import io.github.rashkash103.hermes.ui.mascot.Turtle
import io.github.rashkash103.hermes.ui.mascot.TurtleMood
import javax.inject.Inject
import kotlinx.coroutines.launch

/** How many taps on the app's version turn developer options on, as on Android itself. */
const val DEVELOPER_TAPS = 7

@HiltViewModel
class DeveloperViewModel @Inject constructor(private val settings: SettingsStore) : ViewModel() {
  fun turnOff(then: () -> Unit) {
    viewModelScope.launch {
      settings.setDeveloperMode(false)
      then()
    }
  }
}

@Composable
fun DeveloperRoute(onBack: () -> Unit, onTurtles: () -> Unit, viewModel: DeveloperViewModel = hiltViewModel()) {
  DeveloperScreen(onBack, onTurtles) { viewModel.turnOff(onBack) }
}

/** Things for trying the app out: hidden until the version is tapped seven times. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DeveloperScreen(onBack: () -> Unit, onTurtles: () -> Unit, onTurnOff: () -> Unit) {
  AdminScaffold("Developer options", "For trying the app out", "developer", onBack, false, {}) {
    LazyColumn(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      item {
        SegmentedListItem(
          onClick = onTurtles,
          shapes = ListItemDefaults.segmentedShapes(index = 0, count = 1),
          leadingContent = { Turtle(TurtleMood.Happy, size = 32.dp) },
          supportingContent = { Text("Every mood and scene the turtle plays, moving.") },
          trailingContent = { Icon(painterResource(R.drawable.ic_chevron_right), null) },
          modifier = Modifier.testTag("developer-turtles"),
        ) { Text("Turtle gallery") }
      }
      item {
        OutlinedButton(onClick = onTurnOff, modifier = Modifier.padding(top = 24.dp).testTag("developer-off")) {
          Text("Turn off developer options")
        }
      }
    }
  }
}

private val moodNotes = mapOf(
  TurtleMood.Idle to "Nothing going on",
  TurtleMood.Working to "Hermes is working",
  TurtleMood.Happy to "Something went right",
  TurtleMood.Alert to "Hermes needs you",
  TurtleMood.Worried to "Something failed",
  TurtleMood.Asleep to "Nothing here yet",
  TurtleMood.Offline to "Can't reach the bridge",
  TurtleMood.Thinking to "Hermes is reasoning",
  TurtleMood.Waving to "A turn finished",
  TurtleMood.Celebrating to "Every to-do done",
)

/** Every turtle animation at once: the moods, then the scenes, which can be replayed and finished. */
@Composable
fun TurtleGalleryScreen(onBack: () -> Unit) {
  AdminScaffold("Turtle gallery", "Every animation the turtle plays", "turtle-gallery", onBack, false, {}) {
    LazyVerticalGrid(
      columns = GridCells.Adaptive(150.dp),
      contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 32.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      items(TurtleMood.entries) { mood ->
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.testTag("turtle-${mood.name.lowercase()}")) {
          Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Turtle(mood, size = 96.dp, contentDescription = mood.name)
            Text(mood.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
            Text(moodNotes[mood].orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
          }
        }
      }
      item(span = { GridItemSpan(maxLineSpan) }) {
        Scene("Compressing", "Stomping the thread flat", "stomp") { done -> StompingTurtle(done) }
      }
      item(span = { GridItemSpan(maxLineSpan) }) {
        Scene("Starting over", "Shouting, then kicking it into the pit", "kick") { done -> KickingTurtle(done) }
      }
    }
  }
}

/** A scene, with Hermes finishing it on a switch and a button to play it from the start. */
@Composable
private fun Scene(title: String, note: String, tag: String, scene: @Composable (done: Boolean) -> Unit) {
  var done by remember { mutableStateOf(false) }
  var run by remember { mutableIntStateOf(0) }
  Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.testTag("turtle-$tag")) {
    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
      Text(title, style = MaterialTheme.typography.titleMedium)
      Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      key(run) { scene(done) }
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Hermes finished", style = MaterialTheme.typography.bodyMedium)
        Switch(done, { done = it }, modifier = Modifier.testTag("turtle-$tag-done"))
        OutlinedButton(onClick = { done = false; run++ }, modifier = Modifier.testTag("turtle-$tag-replay")) {
          Icon(painterResource(R.drawable.ic_restart_alt), null, Modifier.padding(end = 8.dp))
          Text("Replay")
        }
      }
    }
  }
}
