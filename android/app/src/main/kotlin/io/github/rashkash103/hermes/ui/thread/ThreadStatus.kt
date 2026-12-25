package io.github.rashkash103.hermes.ui.thread

import androidx.compose.foundation.layout.width
import androidx.compose.material3.toShape
import androidx.compose.material3.MaterialShapes
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExperimentalMaterial3Api
import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.HermesNotification
import io.github.rashkash103.hermes.data.ProcessOutput
import io.github.rashkash103.hermes.data.SessionControl
import io.github.rashkash103.hermes.data.TodoList
import io.github.rashkash103.hermes.data.ThinkingPhrase
import io.github.rashkash103.hermes.data.ThinkingStyle
import io.github.rashkash103.hermes.data.Transcript
import io.github.rashkash103.hermes.data.ToolStatus
import io.github.rashkash103.hermes.data.TranscriptItem
import io.github.rashkash103.hermes.data.Usage
import io.github.rashkash103.hermes.ui.theme.CodeStyle
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What Hermes is doing while a turn runs: the status line, step and provider-wait phrase. */
internal fun workingLabel(t: Transcript, style: ThinkingStyle = ThinkingStyle()): String = when {
  waitingOnYou(t) != null -> waitingOnYou(t)!!
  t.compacting -> t.status ?: "Compacting the conversation"
  t.status != null -> t.status
  style.words && t.thinking != null -> ThinkingPhrase.parse(t.thinking)?.label(style.faces) ?: "Working"
  t.step != null && t.step > 1 -> "Working · step ${t.step}"
  else -> "Working"
}.trimEnd('.', '…', ' ')

/** What Hermes is waiting for from the person, if the turn is paused on them. */
/**
 * The turtle's mood while a turn runs, in the order Hermes picks its own pet's (agent/pet/state.py
 * derive_pet_state): paused on the person, then a tool running, then reasoning, else at work.
 */
internal fun workingMood(t: Transcript): io.github.rashkash103.hermes.ui.mascot.TurtleMood {
  val last = t.items.lastOrNull()
  return when {
    waitingOnYou(t) != null -> io.github.rashkash103.hermes.ui.mascot.TurtleMood.Alert
    last is TranscriptItem.Tool && (last.status == ToolStatus.Running || last.status == ToolStatus.Generating) -> io.github.rashkash103.hermes.ui.mascot.TurtleMood.Working
    last is TranscriptItem.Thinking && last.streaming -> io.github.rashkash103.hermes.ui.mascot.TurtleMood.Thinking
    else -> io.github.rashkash103.hermes.ui.mascot.TurtleMood.Working
  }
}

/** How the turtle takes a turn's end, as Hermes' pet does: worried at a failure, a jump when every to-do is done, else a wave. */
internal fun endingMood(t: Transcript): io.github.rashkash103.hermes.ui.mascot.TurtleMood {
  val failed = (t.items.lastOrNull() as? TranscriptItem.Notice)?.isError == true || t.items.lastOrNull() is TranscriptItem.TurnFailure
  val todos = t.todos?.items.orEmpty()
  return when {
    failed -> io.github.rashkash103.hermes.ui.mascot.TurtleMood.Worried
    todos.isNotEmpty() && todos.all { it.status == "completed" || it.status == "cancelled" } -> io.github.rashkash103.hermes.ui.mascot.TurtleMood.Celebrating
    else -> io.github.rashkash103.hermes.ui.mascot.TurtleMood.Waving
  }
}

internal fun waitingOnYou(t: Transcript): String? = when (val prompt = t.openPrompt) {
  is TranscriptItem.Approval -> "Waiting for your approval"
  is TranscriptItem.Question -> "Waiting for your answer"
  else -> if (prompt == null && t.items.any { it is TranscriptItem.Connection && !it.settled }) "Waiting for you to sign in" else null
}

/** The phone's [ThinkingStyle], provided at the root from the settings. */
val LocalThinkingStyle = staticCompositionLocalOf { ThinkingStyle() }

/** Whether [ThreadStatusStrip] has anything to show. */
internal fun hasStatus(t: Transcript): Boolean =
  visibleTodos(t) != null || t.control != null || t.processes.isNotEmpty()

/** The task list, until the turn that finished it is over: a done list has nothing left to say. */
internal fun visibleTodos(t: Transcript): TodoList? =
  t.todos?.takeUnless { list -> !t.running && list.items.all { it.status == "completed" || it.status == "cancelled" } }

/**
 * The strip above the composer: the task list, goal / loop / heartbeat and background processes.
 * Each part shows only when Hermes has something to say. The context meter sits by the model chip.
 */
@Composable
fun ThreadStatusStrip(t: Transcript, onProcesses: () -> Unit, modifier: Modifier = Modifier, onControl: (String) -> Unit = {}) {
  Column(modifier.fillMaxWidth().animateContentSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    visibleTodos(t)?.let { TodoStrip(it) }
    val chips = controlChips(t.control, onControl) + listOfNotNull(
      t.processes.values.count { it.open }.takeIf { it > 0 }?.let { n -> Chip(R.drawable.ic_terminal, if (n == 1) "1 process" else "$n processes", onProcesses) },
      t.processes.takeIf { it.isNotEmpty() && it.values.none { p -> p.open } }?.let { Chip(R.drawable.ic_terminal, "Output", onProcesses) },
    )
    if (chips.isNotEmpty()) {
      Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        chips.forEach { c ->
          AssistChip(
            onClick = { c.onClick?.invoke() },
            enabled = true,
            label = { Text(c.text, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(painterResource(c.icon), null, Modifier.size(18.dp)) },
            modifier = Modifier.testTag("status-chip"),
          )
        }
      }
    }
  }
}

private data class Chip(val icon: Int, val text: String, val onClick: (() -> Unit)? = null)

private fun controlChips(c: SessionControl?, onControl: (String) -> Unit): List<Chip> {
  c ?: return emptyList()
  return listOfNotNull(
    c.goal?.let { g ->
      val turns = if (g.turnsUsed != null && g.maxTurns != null) " · ${g.turnsUsed}/${g.maxTurns}" else ""
      Chip(R.drawable.ic_flag, (if (g.status == "active") "" else "${g.status.replaceFirstChar { it.uppercase() }}: ") + g.title + turns) { onControl("goal") }
    },
    c.loop?.let { l ->
      Chip(R.drawable.ic_repeat, "Loop" + (l.intervalSeconds?.let { " every ${interval(it)}" } ?: "") + (if (l.status != "active") " · ${l.status}" else "")) { onControl("loop") }
    },
    c.heartbeat?.let { h ->
      Chip(R.drawable.ic_monitor_heart, "Heartbeat" + (h.intervalSeconds?.let { " every ${interval(it)}" } ?: "") + (if (h.status != "active") " · ${h.status}" else "")) {
        onControl("heartbeat")
      }
    },
  )
}

/**
 * A goal, loop or heartbeat: what it is, how far along, and its controls (session.control). The
 * goal's gates and wait aren't here: gates run shell commands with no approval.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ControlSheet(
  control: SessionControl,
  which: String,
  onAction: (String) -> Unit,
  onDismiss: () -> Unit,
  onAddSubgoal: (String, io.github.rashkash103.hermes.data.Goal) -> Unit = { _, _ -> },
) {
  ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.testTag("control-sheet")) {
    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      @Composable
      fun Header(icon: Int, kind: String, status: String) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          Icon(painterResource(icon), null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
          Text(kind, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
          Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.secondaryContainer) {
            Text(status.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
          }
        }
      }

      @Composable
      fun Actions(vararg actions: Pair<String, String>, destructive: Pair<String, String>?) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          actions.forEach { (label, action) ->
            androidx.compose.material3.FilledTonalButton(onClick = { onAction(action) }, modifier = Modifier.testTag("control-$action")) { Text(label) }
          }
          destructive?.let { (label, action) ->
            androidx.compose.material3.OutlinedButton(
              onClick = {
                onAction(action)
                onDismiss()
              },
              colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
              modifier = Modifier.testTag("control-$action"),
            ) { Text(label) }
          }
        }
      }
      val dim = MaterialTheme.colorScheme.onSurfaceVariant
      when (which) {
        "goal" -> control.goal?.let { g ->
          Header(R.drawable.ic_flag, "Goal", g.status)
          Text(g.title, style = MaterialTheme.typography.bodyLarge)
          if (g.turnsUsed != null && g.maxTurns != null && g.maxTurns > 0) {
            androidx.compose.material3.LinearWavyProgressIndicator(
              progress = { (g.turnsUsed.toFloat() / g.maxTurns).coerceIn(0f, 1f) },
              modifier = Modifier.fillMaxWidth(),
            )
            Text("Turn ${g.turnsUsed} of ${g.maxTurns}", style = MaterialTheme.typography.labelMedium, color = dim)
          }
          g.lastVerdict?.let { Text("Last check: $it", style = MaterialTheme.typography.labelMedium, color = dim) }
          if (g.subgoals.isNotEmpty()) {
            Text("Subgoals", style = MaterialTheme.typography.titleSmall)
            g.subgoals.forEachIndexed { i, s ->
              // Hermes v1.0.8 marks each once the judge has evidence: "✓ " met, "○ " not yet.
              val (met, text) = subgoalMark(s)
              androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                if (met != null) {
                  androidx.compose.material3.Icon(
                    androidx.compose.ui.res.painterResource(if (met) io.github.rashkash103.hermes.R.drawable.ic_check_circle else io.github.rashkash103.hermes.R.drawable.ic_radio_button_unchecked),
                    contentDescription = if (met) "Met" else "Not yet",
                    tint = if (met) MaterialTheme.colorScheme.primary else dim,
                    modifier = Modifier.padding(end = 8.dp).size(16.dp),
                  )
                }
                Text("${i + 1}. $text", style = MaterialTheme.typography.bodyMedium)
              }
            }
          }
          if (g.status == "active" || g.status == "paused") {
            // Text the judge checks the goal against; it runs nothing (the proxy allows subgoal.add).
            var subgoal by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf("") }
            androidx.compose.material3.OutlinedTextField(
              value = subgoal,
              onValueChange = { subgoal = it.take(500) },
              label = { Text("Add a subgoal") },
              singleLine = true,
              trailingIcon = {
                androidx.compose.material3.IconButton(
                  onClick = {
                    onAddSubgoal(subgoal, g)
                    subgoal = ""
                  },
                  enabled = subgoal.isNotBlank(),
                  modifier = Modifier.testTag("subgoal-add"),
                ) { Icon(painterResource(R.drawable.ic_add), contentDescription = "Add subgoal") }
              },
              modifier = Modifier.fillMaxWidth().testTag("subgoal-field"),
            )
          }
          when (g.status) {
            "active" -> Actions("Pause" to "goal.pause", destructive = "Clear goal" to "goal.clear")
            "paused" -> Actions("Resume" to "goal.resume", destructive = "Clear goal" to "goal.clear")
            else -> Actions(destructive = "Clear goal" to "goal.clear")
          }
        }
        "loop" -> control.loop?.let { l ->
          Header(R.drawable.ic_repeat, "Loop", l.status)
          Text(l.prompt, style = MaterialTheme.typography.bodyLarge)
          val facts = listOfNotNull(
            l.intervalSeconds?.let { "Every ${interval(it)}" },
            l.ticksFired?.let { if (it == 1) "Ran once" else "Ran $it times" },
            l.nextDueAtMillis?.takeIf { l.status == "active" }?.let { "Next ${android.text.format.DateUtils.getRelativeTimeSpanString(it)}" },
          )
          if (facts.isNotEmpty()) Text(facts.joinToString("  ·  "), style = MaterialTheme.typography.labelMedium, color = dim)
          when (l.status) {
            "active" -> Actions("Pause" to "loop.pause", destructive = "Stop loop" to "loop.stop")
            "paused" -> Actions("Resume" to "loop.resume", destructive = "Stop loop" to "loop.stop")
            else -> Actions(destructive = "Stop loop" to "loop.stop")
          }
        }
        "heartbeat" -> control.heartbeat?.let { h ->
          Header(R.drawable.ic_monitor_heart, "Heartbeat", h.status)
          Text(h.prompt, style = MaterialTheme.typography.bodyLarge)
          h.intervalSeconds?.let { Text("Every ${interval(it)}", style = MaterialTheme.typography.labelMedium, color = dim) }
          when (h.status) {
            "active" -> Actions("Pause" to "heartbeat.pause", destructive = "Clear" to "heartbeat.clear")
            "paused" -> Actions("Resume" to "heartbeat.resume", destructive = "Clear" to "heartbeat.clear")
            else -> Actions(destructive = "Clear" to "heartbeat.clear")
          }
        }
      }
    }
  }
}

private fun interval(seconds: Long) = when {
  seconds % 3600 == 0L -> "${seconds / 3600} h"
  seconds % 60 == 0L -> "${seconds / 60} min"
  else -> "$seconds s"
}

/** How full the context window is, as a ring and a percentage, plus the cost so far when Hermes knows it. */
@Composable
fun ContextMeter(u: Usage, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
  val percent = u.contextPercent ?: return
  val cost = u.costUsd?.takeIf { it > 0 }?.let { " · $" + String.format(java.util.Locale.US, "%.2f", it) }.orEmpty()
  Surface(
    onClick = onClick ?: {},
    enabled = onClick != null,
    shape = MaterialTheme.shapes.extraLarge,
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = modifier.testTag("context-meter").semantics(mergeDescendants = true) {
      contentDescription = "Context $percent% used$cost"
    },
  ) {
    Row(
      Modifier.padding(horizontal = 10.dp).height(32.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      CircularProgressIndicator(
        progress = { percent.coerceIn(0, 100) / 100f },
        modifier = Modifier.size(16.dp),
        strokeWidth = 2.5.dp,
        trackColor = MaterialTheme.colorScheme.outlineVariant,
      )
      Text("$percent%$cost", style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
  }
}

/** The agent's task list: progress, the active task, and the whole list on tap. */
@Composable
fun TodoStrip(todos: TodoList, modifier: Modifier = Modifier) {
  var open by rememberSaveable { mutableStateOf(false) }
  Surface(
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    shape = MaterialTheme.shapes.large,
    modifier = modifier.fillMaxWidth().testTag("todo-strip"),
  ) {
    Column(
      Modifier.clickable(role = Role.Button, onClickLabel = if (open) "Hide tasks" else "Show tasks") { open = !open }
        .padding(horizontal = 12.dp, vertical = 8.dp).animateContentSize(),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(R.drawable.ic_checklist), null, Modifier.size(18.dp))
        Text(
          todos.active?.content ?: "Tasks",
          style = MaterialTheme.typography.labelLarge,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
        Text("${todos.done}/${todos.items.size}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      LinearWavyProgressIndicator(
        progress = { todos.done.toFloat() / todos.items.size.coerceAtLeast(1) },
        modifier = Modifier.fillMaxWidth().height(6.dp),
        amplitude = { 0.5f },
      )
      AnimatedVisibility(open) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          todos.items.forEach { todo ->
            Row(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier.padding(start = if (todo.parent != null) 20.dp else 0.dp),
            ) {
              Icon(
                painterResource(
                  when (todo.status) {
                    "completed" -> R.drawable.ic_check_circle
                    "in_progress" -> R.drawable.ic_pending
                    "cancelled" -> R.drawable.ic_cancel
                    else -> R.drawable.ic_radio_button_unchecked
                  },
                ),
                todo.status.replace('_', ' '),
                Modifier.size(16.dp),
                tint = if (todo.status == "in_progress") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Text(
                todo.content,
                style = MaterialTheme.typography.bodySmall,
                textDecoration = if (todo.status == "completed" || todo.status == "cancelled") TextDecoration.LineThrough else null,
              )
            }
          }
        }
      }
    }
  }
}

/** A reply Hermes suggests for the finished turn. Tapping puts it in the composer. */
@Composable
fun SuggestionRow(text: String, onUse: (String) -> Unit, modifier: Modifier = Modifier) {
  SuggestionChip(
    onClick = { onUse(text) },
    label = { Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    icon = { Icon(painterResource(R.drawable.ic_lightbulb), null, Modifier.size(18.dp)) },
    modifier = modifier.testTag("suggestion"),
  )
}

/** Hermes' notifications: sticky ones stay until cleared or dismissed; timed ones go by themselves. */
@Composable
fun NotificationBanners(notifications: List<HermesNotification>, onDismiss: (String) -> Unit, modifier: Modifier = Modifier) {
  Column(modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
    notifications.forEach { n ->
      LaunchedEffect(n.key, n.shownAt) {
        if (!n.sticky) {
          delay(n.ttlMillis ?: 6_000)
          onDismiss(n.key)
        }
      }
      val colors = MaterialTheme.colorScheme
      val (bg, fg, icon) = when (n.level) {
        "error" -> Triple(colors.errorContainer, colors.onErrorContainer, R.drawable.ic_error)
        "warn", "warning" -> Triple(colors.tertiaryContainer, colors.onTertiaryContainer, R.drawable.ic_warning)
        "success" -> Triple(colors.primaryContainer, colors.onPrimaryContainer, R.drawable.ic_check_circle)
        else -> Triple(colors.secondaryContainer, colors.onSecondaryContainer, R.drawable.ic_notifications)
      }
      Surface(color = bg, contentColor = fg, modifier = Modifier.fillMaxWidth().testTag("notification")) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          Icon(painterResource(icon), null, Modifier.size(20.dp))
          Column(Modifier.weight(1f)) {
            Text(n.text, style = MaterialTheme.typography.bodyMedium)
            n.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
          }
          IconButton(onClick = { onDismiss(n.key) }) { Icon(painterResource(R.drawable.ic_close), "Dismiss") }
        }
      }
    }
  }
}

/** Output of the background processes Hermes started, newest last. */
@Composable
fun ProcessesSheet(processes: Collection<ProcessOutput>, onDismiss: () -> Unit, onStop: ((String) -> Unit)? = null) {
  ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.testTag("processes-sheet")) {
    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Text("Processes", style = MaterialTheme.typography.titleLarge)
      if (processes.isEmpty()) Text("No output yet.", style = MaterialTheme.typography.bodyMedium)
      processes.forEach { p ->
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (p.open) LoadingIndicator(Modifier.size(20.dp)) else Icon(painterResource(R.drawable.ic_check_circle), "Finished", Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
              Text(
                p.command ?: p.id,
                style = MaterialTheme.typography.labelLarge.merge(CodeStyle),
                maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
              )
              val state = when {
                p.open -> "Running"
                p.exitCode == null -> "Finished"
                p.exitCode == 0 -> "Finished"
                p.exitCode < 0 -> "Stopped"
                else -> "Exited with ${p.exitCode}"
              }
              Text(state, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (p.open && onStop != null) {
              var stopping by remember(p.id) { mutableStateOf(false) }
              androidx.compose.material3.OutlinedButton(
                onClick = {
                  stopping = true
                  onStop(p.id)
                },
                enabled = !stopping,
                modifier = Modifier.testTag("process-stop-${p.id}"),
              ) { Text("Stop") }
            }
          }
          Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
            SelectionContainer {
              Text(
                p.output.takeLast(8_000).ifEmpty { " " },
                style = MaterialTheme.typography.bodySmall.merge(CodeStyle),
                modifier = Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState(), reverseScrolling = true).horizontalScroll(rememberScrollState()).padding(12.dp),
              )
            }
          }
        }
      }
    }
  }
}

/** Hearts that float up when the user's thanks gets a reaction ("reaction" events). */
@Composable
fun FloatingHearts(vibes: Int, modifier: Modifier = Modifier) {
  val hearts = remember { mutableStateListOf<Int>() }
  var seen by remember { mutableIntStateOf(vibes) }
  LaunchedEffect(vibes) {
    if (vibes > seen) repeat(5) { hearts += vibes * 10 + it }
    seen = vibes
  }
  Box(modifier.fillMaxSize().semantics { if (hearts.isNotEmpty()) contentDescription = "Hermes sent hearts" }, contentAlignment = Alignment.BottomEnd) {
    hearts.toList().forEach { id ->
      key(id) {
        val rise = remember { Animatable(0f) }
        val drift = remember { Random(id).nextInt(-40, 40) }
        LaunchedEffect(Unit) {
          launch { rise.animateTo(1f, tween(1_600 + (id % 5) * 150)) }.join()
          hearts.remove(id)
        }
        Icon(
          painterResource(R.drawable.ic_favorite),
          null,
          tint = MaterialTheme.colorScheme.error,
          modifier = Modifier
            .padding(end = 48.dp, bottom = 120.dp)
            .offset { IntOffset((drift * density).roundToInt(), (-320 * rise.value * density).roundToInt()) }
            .graphicsLayer { alpha = 1f - rise.value; scaleX = 0.8f + rise.value; scaleY = 0.8f + rise.value }
            .size(28.dp),
        )
      }
    }
  }
}

/**
 * The line at the end of the chat while Hermes works, as in Claude Code: a loading shape, Hermes'
 * thinking words ("Forging…") swapping in as each model call starts, and the time the turn has run.
 */
@Composable
internal fun WorkingRow(t: Transcript, modifier: Modifier = Modifier) {
  val label = workingLabel(t, LocalThinkingStyle.current) + "…"
  var seconds by remember(t.turnId) { mutableIntStateOf(0) }
  LaunchedEffect(t.turnId) {
    val start = SystemClock.elapsedRealtime()
    while (true) {
      delay(1_000)
      seconds = ((SystemClock.elapsedRealtime() - start) / 1_000).toInt()
    }
  }
  Row(
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    modifier = modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
  ) {
    val waiting = waitingOnYou(t) != null
    io.github.rashkash103.hermes.ui.mascot.Turtle(workingMood(t), size = 48.dp)
    val motion = MaterialTheme.motionScheme
    AnimatedContent(
      targetState = label,
      transitionSpec = {
        (slideInVertically(motion.defaultSpatialSpec()) { it / 2 } + fadeIn(motion.defaultEffectsSpec()))
          .togetherWith(slideOutVertically(motion.fastSpatialSpec()) { -it / 2 } + fadeOut(motion.fastEffectsSpec()))
      },
      label = "thinking words",
    ) { text ->
      Text(
        text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.labelLarge,
        color = if (waiting) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
      )
    }
    if (!waiting) elapsedLabel(seconds)?.let {
      Text("· $it", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

/** "12s", "1m 05s"; nothing for the first few seconds, when a count only flickers. */
internal fun elapsedLabel(seconds: Int): String? = when {
  seconds < 3 -> null
  seconds < 60 -> "${seconds}s"
  else -> "${seconds / 60}m ${(seconds % 60).toString().padStart(2, '0')}s"
}

/**
 * The thread's checkpoints: snapshots Hermes took of the workspace before the agent changed
 * files. A row opens what changed since; Restore asks for biometrics.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CheckpointsSheet(
  state: io.github.rashkash103.hermes.data.CheckpointsState,
  running: Boolean,
  onDiff: (String) -> Unit,
  onRestore: (io.github.rashkash103.hermes.data.Checkpoint) -> Unit,
  onDismiss: () -> Unit,
) {
  ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.testTag("checkpoints-sheet")) {
    Column(
      Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp).verticalScroll(rememberScrollState()),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text("Checkpoints", style = MaterialTheme.typography.titleLarge)
      Text(
        "Hermes saves the workspace before the agent changes files. Restoring puts the files back and may undo the turn that changed them.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      state.error?.let { io.github.rashkash103.hermes.ui.components.ErrorNote(it) }
      when {
        state.loading -> LoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
        !state.enabled -> Text("Checkpoints are off in Hermes' config.", style = MaterialTheme.typography.bodyMedium)
        state.list.isEmpty() -> Text("No checkpoints in this thread yet.", style = MaterialTheme.typography.bodyMedium)
      }
      var open by remember { mutableStateOf<String?>(null) }
      state.list.forEach { c ->
        val expanded = open == c.hash
        androidx.compose.material3.Card(
          onClick = {
            open = if (expanded) null else c.hash
            if (!expanded) onDiff(c.hash)
          },
          colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
          shape = MaterialTheme.shapes.large,
          modifier = Modifier.fillMaxWidth().testTag("checkpoint-${c.hash}"),
        ) {
          Column(Modifier.padding(16.dp).animateContentSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
              Icon(painterResource(R.drawable.ic_history), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
              Column(Modifier.weight(1f)) {
                Text(c.message.ifBlank { "Checkpoint" }, style = MaterialTheme.typography.titleSmall)
                Text(
                  checkpointTime(c.timestamp) + "  ·  " + c.hash.take(8),
                  style = MaterialTheme.typography.labelMedium.merge(CodeStyle),
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
            if (expanded) {
              val diff = state.diffs[c.hash]
              if (diff == null) {
                LoadingIndicator(Modifier.size(32.dp))
              } else {
                if (diff.stat.isNotBlank()) {
                  Text(diff.stat.trim(), style = MaterialTheme.typography.bodySmall.merge(CodeStyle))
                }
                if (diff.diff.isNotBlank()) {
                  io.github.rashkash103.hermes.ui.components.DiffView(diff.diff)
                } else {
                  Text("Nothing changed since.", style = MaterialTheme.typography.bodyMedium)
                }
              }
              val restoring = state.restoring == c.hash
              androidx.compose.material3.FilledTonalButton(
                onClick = { onRestore(c) },
                enabled = !running && state.restoring == null,
                modifier = Modifier.testTag("checkpoint-restore"),
              ) {
                if (restoring) LoadingIndicator(Modifier.size(20.dp)) else Icon(painterResource(R.drawable.ic_fingerprint), null, Modifier.size(18.dp))
                Text("  Restore")
              }
              if (running) {
                Text("Wait for Hermes to finish first.", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
              }
            }
          }
        }
      }
    }
  }
}

/** A checkpoint's ISO time as the phone's local date and time; the raw text if it doesn't parse. */
internal fun checkpointTime(iso: String): String = runCatching {
  val at = java.time.OffsetDateTime.parse(iso).atZoneSameInstant(java.time.ZoneId.systemDefault())
  at.format(java.time.format.DateTimeFormatter.ofLocalizedDateTime(java.time.format.FormatStyle.SHORT))
}.getOrElse { iso }

/** What fills the context window: a bar of the window by part, then each part and what's free. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ContextSheet(state: io.github.rashkash103.hermes.data.ContextState, onDismiss: () -> Unit) {
  ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.testTag("context-sheet")) {
    Column(
      Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp).verticalScroll(rememberScrollState()),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text("Context", style = MaterialTheme.typography.titleLarge)
      state.error?.let { io.github.rashkash103.hermes.ui.components.ErrorNote(it) }
      if (state.loading) LoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
      state.breakdown?.let { ContextBreakdownView(it) }
    }
  }
}

@Composable
internal fun ContextBreakdownView(b: io.github.rashkash103.hermes.data.ContextBreakdown) {
  val tokens = io.github.rashkash103.hermes.data.ContextBreakdown::tokens
  val colors = MaterialTheme.colorScheme
  val palette = listOf(
    colors.primary, colors.tertiary, colors.secondary, colors.primary.copy(alpha = 0.55f),
    colors.tertiary.copy(alpha = 0.55f), colors.secondary.copy(alpha = 0.55f), colors.outline, colors.inversePrimary,
  )
  val window = if (b.max > 0) b.max else b.total
  Text(
    buildString {
      if (b.model.isNotBlank()) append(b.model).append(" · ")
      append(tokens(b.used))
      if (b.max > 0) append(" of ").append(tokens(b.max)).append(" (").append(b.percent).append("%)")
      append(if (b.estimated) ", estimated" else "")
    },
    style = MaterialTheme.typography.bodyMedium,
    color = colors.onSurfaceVariant,
  )
  if (b.parts.isEmpty()) {
    Text("Hermes hasn't measured this thread yet: send a message first.", style = MaterialTheme.typography.bodyMedium)
    return
  }
  // The window as one bar: each part's share, then what's free.
  Row(
    Modifier.fillMaxWidth().height(20.dp).clip(MaterialTheme.shapes.extraLarge).background(colors.surfaceContainerHighest)
      .semantics { contentDescription = "${b.percent}% of the context window used" },
  ) {
    b.parts.forEachIndexed { i, p ->
      val share = (p.tokens.toFloat() / window).coerceIn(0f, 1f)
      if (i > 0) Spacer(Modifier.width(2.dp))
      if (share > 0f) Box(Modifier.weight(share).fillMaxHeight().background(palette[i % palette.size]))
    }
    val free = (1f - b.parts.sumOf { it.tokens }.toFloat() / window).coerceIn(0f, 1f)
    if (free > 0f) {
      Spacer(Modifier.width(2.dp))
      Spacer(Modifier.weight(free))
    }
  }
  Column(Modifier.testTag("context-parts")) {
    b.parts.forEachIndexed { i, p ->
      ContextRow(palette[i % palette.size], p.label, tokens(p.tokens), share = p.tokens.toFloat() / window)
    }
    if (b.max > 0) {
      val free = (b.max - b.used).coerceAtLeast(0)
      ContextRow(colors.surfaceContainerHighest, "Free", tokens(free), share = free.toFloat() / b.max)
    }
  }
  Text(
    "Parts are Hermes' estimate of what each adds to the prompt; the total is from the model's last reply when it reports one.",
    style = MaterialTheme.typography.bodySmall,
    color = colors.onSurfaceVariant,
  )
  b.cache?.takeIf { it.expected + it.surprises + it.subagentSurprises > 0 }?.let { CacheMissLines(it) }
}

/** The prompt cache's misses: those Hermes caused, those it didn't and what they cost. */
@Composable
private fun CacheMissLines(m: io.github.rashkash103.hermes.data.ContextBreakdown.CacheMisses) {
  val tokens = io.github.rashkash103.hermes.data.ContextBreakdown::tokens
  val colors = MaterialTheme.colorScheme
  Column(Modifier.padding(top = 12.dp).testTag("cache-misses"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text("Prompt cache", style = MaterialTheme.typography.titleSmall)
    fun times(n: Long) = if (n == 1L) "once" else "$n times"
    Text(
      buildString {
        if (m.surprises > 0) {
          append("Missed unexpectedly ").append(times(m.surprises))
          if (m.recached > 0) append(", reading about ").append(tokens(m.recached)).append(" tokens afresh")
          append(".")
        }
        if (m.expected > 0) {
          if (isNotEmpty()) append(" ")
          append("Rebuilt ").append(times(m.expected)).append(" after a change Hermes made.")
        }
        if (m.subagentSurprises > 0) {
          if (isNotEmpty()) append(" ")
          append("Subagents missed ").append(times(m.subagentSurprises)).append(".")
        }
      },
      style = MaterialTheme.typography.bodyMedium,
    )
    m.because?.let {
      Text(
        (if (m.lastExpected) "Last rebuilt because " else "Last missed because ") + it + ".",
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun ContextRow(color: androidx.compose.ui.graphics.Color, label: String, amount: String, share: Float) {
  Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(12.dp).clip(MaterialShapes.Cookie4Sided.toShape()).background(color))
    Spacer(Modifier.width(12.dp))
    Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
    Text(amount, style = MaterialTheme.typography.labelLarge)
    Text(
      "${(share * 100).let { if (it in 0.01f..1f) 1 else it.toInt() }}%",
      style = MaterialTheme.typography.labelLarge,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      textAlign = androidx.compose.ui.text.style.TextAlign.End,
      modifier = Modifier.width(48.dp),
    )
  }
}

/** A subgoal's judge mark, if Hermes gave one ("✓ " met, "○ " not yet), and its text. */
internal fun subgoalMark(s: String): Pair<Boolean?, String> = when {
  s.startsWith("✓ ") -> true to s.removePrefix("✓ ")
  s.startsWith("○ ") -> false to s.removePrefix("○ ")
  else -> null to s
}
