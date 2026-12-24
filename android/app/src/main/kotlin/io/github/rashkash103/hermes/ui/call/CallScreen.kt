package io.github.rashkash103.hermes.ui.call

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AssistChip
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.ui.mascot.Turtle
import io.github.rashkash103.hermes.ui.mascot.TurtleMood
import io.github.rashkash103.hermes.voice.CallPhase
import io.github.rashkash103.hermes.voice.CallState

class CallActions(
  val onMute: (Boolean) -> Unit,
  val onHangUp: () -> Unit,
  /** Leaves the call running and shows the thread (to answer an approval, or read the answer). */
  val onHide: () -> Unit,
  val onGoLive: () -> Unit,
  val onDismiss: () -> Unit,
)

private fun CallPhase.mood(failed: Boolean) = when (this) {
  CallPhase.Connecting -> TurtleMood.Asleep
  CallPhase.Listening -> TurtleMood.Idle
  CallPhase.Hearing -> TurtleMood.Alert
  CallPhase.Thinking -> TurtleMood.Working
  CallPhase.Speaking -> TurtleMood.Happy
  CallPhase.Ended -> if (failed) TurtleMood.Worried else TurtleMood.Asleep
}

private fun CallState.headline() = when (phase) {
  CallPhase.Connecting -> "Calling Hermes…"
  CallPhase.Listening -> "Listening"
  CallPhase.Hearing -> "Go on…"
  CallPhase.Thinking -> activity ?: "Hermes is on it…"
  CallPhase.Speaking -> "Hermes"
  CallPhase.Ended -> ended ?: "Call ended"
}

/** A voice call with Hermes on the open thread: the turtle, what was said, mute and hang up. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CallScreen(state: CallState, title: String, actions: CallActions, modifier: Modifier = Modifier, still: Float? = null) {
  Surface(modifier.fillMaxSize().testTag("call"), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
    Column(
      Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp, vertical = 16.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = actions.onHide, modifier = Modifier.testTag("call-hide")) { Text("Show thread") }
        Spacer(Modifier.weight(1f))
        AssistChip(
          onClick = {},
          label = { Text(if (state.live) "GPT-Live" else "Voice call") },
          leadingIcon = { Icon(painterResource(R.drawable.ic_call), null, Modifier.size(18.dp)) },
        )
      }
      Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, modifier = Modifier.padding(top = 8.dp))
      Spacer(Modifier.weight(1f))
      // The turtle, ringed by whoever is talking.
      CallVisualizer(state.phase, state.level, still = still) {
        Turtle(state.phase.mood(state.ended != null), size = 140.dp, contentDescription = state.headline())
      }
      Text(
        state.headline(),
        style = MaterialTheme.typography.headlineSmall,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = 24.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("call-phase"),
      )
      CallThoughts(state, still, Modifier.padding(top = 16.dp).fillMaxWidth())
      if (state.approval) {
        androidx.compose.material3.Button(
          onClick = actions.onHide,
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.tertiary, contentColor = MaterialTheme.colorScheme.onTertiary),
          contentPadding = ButtonDefaults.contentPaddingFor(ButtonDefaults.MediumContainerHeight),
          modifier = Modifier.padding(top = 16.dp).heightIn(min = ButtonDefaults.MediumContainerHeight).testTag("call-approval"),
        ) {
          Icon(painterResource(R.drawable.ic_gpp_maybe), null, Modifier.padding(end = 8.dp).size(20.dp))
          Text("Hermes needs your OK. Look at it")
        }
      }
      Captions(state, Modifier.weight(1.4f).fillMaxWidth().padding(top = 16.dp))
      if (state.canGoLive && state.phase != CallPhase.Ended) {
        TextButton(onClick = actions.onGoLive, modifier = Modifier.testTag("call-go-live")) { Text("Switch to GPT-Live") }
      }
      Row(horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 16.dp)) {
        if (state.phase == CallPhase.Ended) {
          FilledIconButton(
            onClick = actions.onDismiss,
            modifier = Modifier.size(80.dp).testTag("call-close"),
          ) { Icon(painterResource(R.drawable.ic_close), "Close") }
        } else {
          FilledTonalIconToggleButton(
            checked = state.muted,
            onCheckedChange = actions.onMute,
            modifier = Modifier.size(80.dp).testTag("call-mute"),
          ) { Icon(painterResource(if (state.muted) R.drawable.ic_mic_off else R.drawable.ic_mic), if (state.muted) "Unmute" else "Mute", Modifier.size(32.dp)) }
          FilledIconButton(
            onClick = actions.onHangUp,
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
            shape = androidx.compose.foundation.shape.CircleShape,
            modifier = Modifier.size(width = 128.dp, height = 80.dp).testTag("call-hang-up"),
          ) { Icon(painterResource(R.drawable.ic_call_end), "Hang up", Modifier.size(32.dp)) }
        }
      }
    }
  }
}

@Composable
private fun Captions(state: CallState, modifier: Modifier) {
  val list = rememberLazyListState()
  LaunchedEffect(state.captions.size, state.captions.lastOrNull()?.text?.length) {
    if (state.captions.isNotEmpty()) list.animateScrollToItem(state.captions.lastIndex)
  }
  LazyColumn(modifier, state = list, verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom)) {
    items(state.captions) { c ->
      Text(
        c.text,
        style = MaterialTheme.typography.bodyLarge,
        color = if (c.user) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        textAlign = if (c.user) TextAlign.End else TextAlign.Start,
        modifier = Modifier.fillMaxWidth(),
      )
    }
  }
}
