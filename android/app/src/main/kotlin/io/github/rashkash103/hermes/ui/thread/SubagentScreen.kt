package io.github.rashkash103.hermes.ui.thread

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.ui.components.TranscriptActions

@Composable
fun SubagentRoute(
  sessionId: String,
  subagentId: String,
  goal: String,
  onBack: () -> Unit,
  viewModel: SubagentViewModel = hiltViewModel(),
) {
  LaunchedEffect(Unit) { viewModel.start(sessionId, subagentId, goal) }
  val state by viewModel.state.collectAsStateWithLifecycle()
  SubagentScreen(state, onSteer = viewModel::steer, onStop = viewModel::stop, onDismissError = viewModel::dismissError, onBack = onBack)
}

/** A delegated child's own transcript, with Steer and Stop while it runs. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SubagentScreen(
  state: SubagentUiState,
  onSteer: (String) -> Unit,
  onStop: () -> Unit,
  onDismissError: () -> Unit,
  onBack: () -> Unit,
) {
  val snackbar = remember { SnackbarHostState() }
  LaunchedEffect(state.error) {
    val error = state.error ?: return@LaunchedEffect
    snackbar.showSnackbar(error, withDismissAction = true)
    onDismissError()
  }
  Scaffold(
    topBar = {
      TopAppBar(
        navigationIcon = {
          IconButton(onClick = onBack, modifier = Modifier.testTag("subagent-back")) {
            Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back to the thread")
          }
        },
        title = {
          Column {
            Text(state.goal.ifBlank { "Subagent" }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
            Text(
              when {
                !state.loaded -> "Subagent"
                !state.available -> "Subagent · gone"
                state.running -> "Subagent · working"
                else -> "Subagent · finished"
              },
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.testTag("subagent-status"),
            )
          }
        },
      )
    },
    snackbarHost = { SnackbarHost(snackbar) },
    bottomBar = {
      if (state.loaded && state.available && state.running) {
        // Words typed here steer the child; with nothing typed the button stops it.
        Composer(enabled = state.connection is ConnectionState.Connected, running = true, onSend = onSteer, onStop = onStop)
      } else if (state.loaded) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), horizontalArrangement = Arrangement.Center) {
          Text(
            if (state.available) "This subagent has finished." else "Hermes no longer has this subagent's transcript.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag("subagent-finished"),
          )
        }
      }
    },
  ) { padding ->
    Column(Modifier.fillMaxSize().padding(padding)) {
      ConnectionBanner(state.connection)
      if (!state.loaded) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          LoadingIndicator(Modifier.size(64.dp).testTag("subagent-loading"))
        }
      } else {
        TranscriptList(state.transcript, TranscriptActions(), rememberLazyListState())
      }
    }
  }
}
