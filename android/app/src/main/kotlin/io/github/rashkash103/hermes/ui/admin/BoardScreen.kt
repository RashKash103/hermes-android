package io.github.rashkash103.hermes.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rashkash103.hermes.data.KanbanBoard
import io.github.rashkash103.hermes.data.KanbanTask

@Composable
fun BoardRoute(onBack: () -> Unit, viewModel: AdminViewModel = hiltViewModel()) {
  var slug by rememberSaveable { mutableStateOf<String?>(null) }
  LaunchedEffect(slug) { viewModel.loadBoard(slug) }
  val state by viewModel.board.collectAsStateWithLifecycle()
  BoardScreen(state, onBack, onBoard = { slug = it }, onRefresh = { viewModel.loadBoard(slug) })
}

/** Hermes' kanban board, read-only: its tasks by column, Done last; a tap opens a task. */
@Composable
fun BoardScreen(state: Loadable<KanbanBoard>, onBack: () -> Unit, onBoard: (String) -> Unit = {}, onRefresh: () -> Unit = {}) {
  AdminScaffold("Board", "The tasks Hermes is working through", "board", onBack, false, onRefresh) {
    when (state) {
      is Loadable.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator() }
      is Loadable.Failed -> Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        Text(state.message, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = onRefresh) { Text("Try again") }
      }
      is Loadable.Ready -> Board(state.value, onBoard)
    }
  }
}

@Composable
private fun Board(board: KanbanBoard, onBoard: (String) -> Unit) {
  var open by rememberSaveable { mutableStateOf<String?>(null) }
  var showDone by rememberSaveable { mutableStateOf(false) }
  LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.fillMaxSize()) {
    if (board.boards.size > 1) {
      item(key = "boards") {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
          items(board.boards, key = { it.first }) { (slug, name) ->
            FilterChip(selected = slug == board.board, onClick = { onBoard(slug) }, label = { Text(name) }, modifier = Modifier.testTag("board-$slug"))
          }
        }
      }
    }
    if (board.total == 0) {
      item(key = "empty") {
        Text(
          "Nothing on this board. Ask Hermes to plan something as tasks and they show up here.",
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(top = 32.dp).fillMaxWidth(),
          textAlign = TextAlign.Center,
        )
      }
    }
    board.filled.forEach { column ->
      val done = column.key == "done"
      item(key = "h-${column.key}") {
        Text(
          "${column.label} · ${column.tasks.size}",
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp).semantics { heading() },
        )
      }
      if (!done || showDone) {
        items(column.tasks, key = { it.id }) { task ->
          TaskCard(task, open == task.id, onClick = { open = if (open == task.id) null else task.id })
        }
      } else {
        item(key = "show-done") {
          OutlinedButton(onClick = { showDone = true }, modifier = Modifier.testTag("board-show-done")) { Text("Show done") }
        }
      }
    }
  }
}

@Composable
private fun TaskCard(task: KanbanTask, open: Boolean, onClick: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  Surface(onClick = onClick, shape = MaterialTheme.shapes.large, color = colors.surfaceContainer, modifier = Modifier.fillMaxWidth().testTag("board-task-${task.id}")) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(task.title, style = MaterialTheme.typography.titleSmall, maxLines = if (open) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
      task.blockedFor?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = colors.error) }
      if (open) {
        SelectionContainer {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (task.body.isNotBlank()) Text(task.body, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            if (task.result.isNotBlank()) Text("Result: " + task.result, style = MaterialTheme.typography.bodyMedium)
            if (task.error.isNotBlank()) Text("Last error: " + task.error, style = MaterialTheme.typography.bodySmall, color = colors.error)
          }
        }
      } else if (task.body.isNotBlank()) {
        Text(task.body, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
      }
    }
  }
}
