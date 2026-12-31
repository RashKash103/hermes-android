package io.github.rashkash103.hermes.ui.components

import io.github.rashkash103.hermes.ui.artifacts.PreviewPane
import io.github.rashkash103.hermes.ui.artifacts.PreviewCalls
import androidx.compose.runtime.remember
import androidx.compose.material3.IconButton
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.model.rememberMarkdownState
import io.github.rashkash103.hermes.ui.thread.ApprovalAnswer
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.ConnectionTarget
import io.github.rashkash103.hermes.data.ModelSuggestion
import io.github.rashkash103.hermes.data.NoticeTone
import io.github.rashkash103.hermes.data.Reaction
import io.github.rashkash103.hermes.data.SideKind
import io.github.rashkash103.hermes.data.Subagent
import io.github.rashkash103.hermes.data.TranscriptItem
import io.github.rashkash103.hermes.ui.theme.CodeStyle
import java.text.DateFormat
import java.util.Date
import kotlinx.serialization.json.JsonObject

/** What cards can ask the screen to do. Defaults do nothing, for previews. */
data class TranscriptActions(
  val onAnswer: (promptId: String, generation: Long, answer: String) -> Unit = { _, _, _ -> },
  /** Answer a connections card: skip [skip] (target names), then settle it with Continue if [finish]. */
  val onConnection: (opId: String, skip: List<String>, finish: Boolean) -> Unit = { _, _, _ -> },
  /** Switch this thread's model, from a failure's suggestion. */
  val onSwitchModel: (model: String, provider: String?) -> Unit = { _, _ -> },
  /** Plugin session events, "plugin_id.event" -> newest payload, for live plugin cards. */
  val pluginState: Map<String, JsonObject> = emptyMap(),
  /** Answer an approval with one of its choices; the screen asks for biometrics first. */
  /** An approval answered: the choice, and for a batched schedule card the jobs kept (1-based). */
  val onApprove: (TranscriptItem.Approval, String, List<Int>?) -> Unit = { _, _, _ -> },
  /** Answers given here, by prompt id (or request id for sudo and secret). */
  val approvals: Map<String, ApprovalAnswer> = emptyMap(),
  /** Answer a sudo or secret request with a value, or skip it with null. */
  val onValue: (TranscriptItem.ValueRequest, String?) -> Unit = { _, _ -> },
  /** Open a subagent's own transcript; null where that can't be done. */
  val onOpenSubagent: ((Subagent) -> Unit)? = null,
  /** Whether messages show their actions (Copy, Edit…) at all: greyed while one can't be used. */
  val messageActions: Boolean = false,
  /** Edit one of the user's messages; null while that can't be done (Hermes is working). */
  val onEdit: ((TranscriptItem.User) -> Unit)? = null,
  /** Ask again for the reply ending at this key; null while that can't be done. */
  val onRegenerate: ((String) -> Unit)? = null,
  /** A new thread with the history through this reply; null while that can't be done. */
  val onBranch: ((TranscriptItem.Assistant) -> Unit)? = null,
  /** Kept-artifact calls a later one made old (ToolArtifacts.superseded): tool rows, not cards. */
  val supersededArtifacts: Set<String> = emptySet(),
  /** Which version each show_artifact call is, by tool key (ToolArtifacts.versions). */
  val artifactVersions: Map<String, Int> = emptyMap(),
  /** Keys of the replies that end a turn: they get Copy, Regenerate and Branch. */
  val turnEnds: Set<String> = emptySet(),
  /** The user's last message, when the thread stopped without answering it. */
  val unanswered: String? = null,
  /** Reads the thread again, in case the reply came while this phone wasn't looking. */
  val onCheck: (() -> Unit)? = null,
  /** Sends an unanswered message again in place of itself. */
  val onResend: ((TranscriptItem.User) -> Unit)? = null,
  /** Stop a running subagent from its row; null where that can't be done. */
  val onStopSubagent: ((Subagent) -> Unit)? = null,
  /** Open the memory writes waiting for review; null where that can't be done. */
  val onReviewMemory: (() -> Unit)? = null,
  /** Watch Hermes' desktop, from a tool that works on it; null where that can't be done. */
  val onWatchDesktop: (() -> Unit)? = null,
  /** A refused outbox message: send it again, or drop it. */
  val onQueued: (key: String, retry: Boolean) -> Unit = { _, _ -> },
  /** A message waiting behind the running turn: steer it in now (true) or take it back (false). */
  val onWaiting: (key: String, steer: Boolean) -> Unit = { _, _ -> },
  /** Send a message as the user, from a directive (a follow-up chip, a page's button); null where that can't be done. */
  val onSend: ((String) -> Unit)? = null,
)

/** A small label row: icon and text, used as the header of every card here. */
@Composable
private fun CardHeader(icon: Int, text: String, trailing: (@Composable () -> Unit)? = null) {
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Icon(painterResource(icon), null, Modifier.size(18.dp))
    Text(text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
    trailing?.invoke()
  }
}

@Composable
fun Reactions(reactions: List<Reaction>, alignEnd: Boolean, modifier: Modifier = Modifier) {
  if (reactions.isEmpty()) return
  Row(
    modifier.fillMaxWidth().padding(top = 4.dp).testTag("reactions"),
    horizontalArrangement = if (alignEnd) Arrangement.spacedBy(4.dp, Alignment.End) else Arrangement.spacedBy(4.dp),
  ) {
    reactions.forEach { r ->
      Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = if (r.byAgent) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.semantics { contentDescription = (if (r.byAgent) "Hermes reacted " else "You reacted ") + r.emoji },
      ) {
        Text(r.emoji, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
      }
    }
  }
}

/** A failed turn: the reason, when a limit resets, and models Hermes suggests switching to. */
@Composable
fun TurnFailureCard(item: TranscriptItem.TurnFailure, actions: TranscriptActions, modifier: Modifier = Modifier) {
  val uri = LocalUriHandler.current
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer),
    shape = MaterialTheme.shapes.extraLarge,
    modifier = modifier.fillMaxWidth().testTag("failure-card"),
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      CardHeader(R.drawable.ic_error, if (item.retryable) "The run failed. Trying again may work." else "The run failed")
      ErrorNote(item.message, color = MaterialTheme.colorScheme.onErrorContainer, tag = "failure-message", offerLink = item.billingUrl == null)
      item.resetsAtMillis?.let {
        Text("The limit resets at " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) + ".", style = MaterialTheme.typography.bodySmall)
      }
      if (item.suggestions.isNotEmpty() || item.billingUrl != null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          item.suggestions.forEach { s: ModelSuggestion ->
            FilledTonalButton(onClick = { actions.onSwitchModel(s.model, s.provider) }) { Text("Use ${s.label}") }
          }
          item.billingUrl?.let { url -> OutlinedButton(onClick = { uri.openUri(url) }) { Text("Billing") } }
        }
      }
    }
  }
}

/** Subagents of a delegation, nested by parent; each opens to its tools, reasoning and summary. */
@Composable
fun SubagentsCard(
  item: TranscriptItem.Subagents,
  modifier: Modifier = Modifier,
  onOpen: ((Subagent) -> Unit)? = null,
  onStop: ((Subagent) -> Unit)? = null,
) {
  val running = item.agents.count { !it.finished }
  val done = item.agents.size - running
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    shape = MaterialTheme.shapes.large,
    modifier = modifier.fillMaxWidth().testTag("subagents-card"),
  ) {
    Column(Modifier.padding(12.dp).animateContentSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      CardHeader(
        R.drawable.ic_account_tree,
        when {
          running == 0 -> "Subagents · ${item.agents.size} done"
          item.agents.all { it.background || it.finished } -> "Subagents · $running in the background"
          item.agents.size == 1 -> "Subagent · working"
          else -> "Subagents · $done of ${item.agents.size} done"
        },
      ) { if (running > 0) LoadingIndicator(Modifier.size(24.dp)) }
      // Roots first, children indented under their parent.
      fun children(parent: String?): List<Subagent> =
        item.agents.filter { it.parentId == parent || (parent == null && item.agents.none { p -> p.id == it.parentId }) }
      fun draw(agent: Subagent, depth: Int): List<Pair<Subagent, Int>> =
        listOf(agent to depth) + item.agents.filter { it.parentId == agent.id }.flatMap { draw(it, depth + 1) }
      children(null).flatMap { draw(it, 0) }.forEach { (agent, depth) ->
        SubagentRow(agent, depth, onOpen?.takeIf { agent.openable }, onStop?.takeIf { agent.openable && !agent.finished })
      }
    }
  }
}

@Composable
private fun SubagentRow(agent: Subagent, depth: Int, onOpen: ((Subagent) -> Unit)?, onStop: ((Subagent) -> Unit)?) {
  var open by rememberSaveable(agent.id) { mutableStateOf(false) }
  val colors = MaterialTheme.colorScheme
  val statusIcon = when (agent.status) {
    "completed" -> R.drawable.ic_check_circle
    "failed", "error", "timeout" -> R.drawable.ic_error
    "interrupted" -> R.drawable.ic_cancel
    "ended" -> R.drawable.ic_check
    "queued" -> R.drawable.ic_pending
    else -> null
  }
  Column(
    Modifier
      .fillMaxWidth()
      .padding(start = (depth * 16).dp)
      .clickable(role = Role.Button, onClickLabel = if (open) "Hide details" else "Show details") { open = !open }
      .padding(vertical = 6.dp)
      .testTag("subagent-${agent.id}"),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      if (statusIcon != null) {
        Icon(painterResource(statusIcon), agent.status, Modifier.size(18.dp), tint = if (agent.failed) colors.error else colors.primary)
      } else {
        LoadingIndicator(Modifier.size(18.dp))
      }
      Text(agent.goal.ifBlank { "Task ${agent.index + 1}" }, style = MaterialTheme.typography.bodyMedium, maxLines = if (open) 4 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
      agent.durationSeconds?.let { Text(formatDuration(it), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant) }
      if (onStop != null) {
        var stopping by remember(agent.id) { mutableStateOf(false) }
        IconButton(
          onClick = {
            stopping = true
            onStop(agent)
          },
          enabled = !stopping,
          modifier = Modifier.size(32.dp).testTag("subagent-stop-${agent.id}"),
        ) {
          Icon(painterResource(R.drawable.ic_stop_filled), "Stop this subagent", Modifier.size(18.dp))
        }
      }
    }
    val last = agent.tools.lastOrNull()
    val note = when {
      agent.status == "ended" -> "Ended while the app wasn't watching; its result is in the thread."
      agent.background && !agent.finished -> "Running in the background; Hermes reports back when it's done."
      else -> null
    }
    if (note != null) {
      Text(note, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 26.dp))
    }
    if (!open && last != null && !agent.finished) {
      Text(last, style = MaterialTheme.typography.bodySmall.merge(CodeStyle), color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 26.dp))
    }
    AnimatedVisibility(open) {
      Column(Modifier.padding(start = 26.dp, top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        agent.summary?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (agent.tools.isNotEmpty()) {
          Text(agent.tools.takeLast(12).joinToString("\n"), style = MaterialTheme.typography.bodySmall.merge(CodeStyle), color = colors.onSurfaceVariant)
        }
        if (agent.thinking.isNotBlank()) {
          Text(agent.thinking.takeLast(1200), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, fontWeight = FontWeight.Light)
        }
        val facts = listOfNotNull(
          agent.model,
          agent.inputTokens?.let { "${it + (agent.outputTokens ?: 0)} tokens" },
          agent.filesWritten.size.takeIf { it > 0 }?.let { "$it files written" },
          agent.filesRead.size.takeIf { it > 0 }?.let { "$it read" },
        )
        if (facts.isNotEmpty()) Text(facts.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        if (onOpen != null) {
          FilledTonalButton(onClick = { onOpen(agent) }, modifier = Modifier.testTag("subagent-open-${agent.id}")) {
            Text(if (agent.finished) "Open transcript" else "Open, steer or stop")
          }
        }
      }
    }
  }
}

/** Mixture of Agents: the reference answers that fed the aggregator. */
@Composable
fun MixtureCard(item: TranscriptItem.MixtureOfAgents, modifier: Modifier = Modifier) {
  var open by rememberSaveable(item.key) { mutableStateOf(false) }
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    shape = MaterialTheme.shapes.large,
    modifier = modifier.fillMaxWidth().testTag("moa-card"),
  ) {
    Column(
      Modifier.clickable(enabled = item.references.isNotEmpty(), role = Role.Button) { open = !open }.padding(12.dp).animateContentSize(),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      val title = when {
        item.aggregating -> "Combining ${item.references.size} answers" + (item.aggregator?.let { " with $it" } ?: "")
        item.total > 0 -> "Asking reference models · ${item.done}/${item.total}"
        else -> "Asking reference models"
      }
      CardHeader(R.drawable.ic_hub, title) { if (item.references.isNotEmpty()) ExpandIcon(open) }
      if (!item.aggregating && item.total > 0) {
        LinearWavyProgressIndicator(progress = { item.done.toFloat() / item.total }, modifier = Modifier.fillMaxWidth())
      }
      AnimatedVisibility(open) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
          item.references.forEach { ref ->
            Column {
              Text(ref.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
              Text(ref.text.take(4_000), style = MaterialTheme.typography.bodySmall)
            }
          }
        }
      }
    }
  }
}

/** The answer of a /background task or /btw question. */
@Composable
fun SideResultCard(item: TranscriptItem.SideResult, modifier: Modifier = Modifier) {
  Surface(
    color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    shape = MaterialTheme.shapes.extraLarge,
    modifier = modifier.fillMaxWidth().testTag("side-card"),
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      CardHeader(R.drawable.ic_bolt, if (item.kind == SideKind.Btw) "By the way" + (item.question?.let { ": $it" } ?: "") else "Background task done")
      if (item.pending) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          androidx.compose.material3.LoadingIndicator(Modifier.size(28.dp).testTag("side-pending"))
          Text("Answering on the side…", style = MaterialTheme.typography.bodyMedium)
        }
      } else {
        val state = rememberMarkdownState(item.text, retainState = true, immediate = true)
        SelectionContainer { Markdown(state) }
      }
    }
  }
}

/**
 * A preview Hermes opened. Web links open in the browser, and a page or picture in Hermes' working
 * folder in the preview pane; localhost and other files can't be reached from here.
 */
@Composable
fun PreviewCard(item: TranscriptItem.Preview, modifier: Modifier = Modifier) {
  val uri = LocalUriHandler.current
  val reachable = isPhoneReachable(item.url)
  val file = PreviewCalls.isFile(item.url)
  var pane by rememberSaveable { mutableStateOf(false) }
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    shape = MaterialTheme.shapes.large,
    modifier = modifier.fillMaxWidth().testTag("preview-card"),
  ) {
    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Icon(painterResource(R.drawable.ic_visibility), null, Modifier.size(20.dp))
      Column(Modifier.weight(1f)) {
        Text(item.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
          if (reachable || file) item.url else "${item.url}\nOn the Hermes host; open it on the desktop.",
          style = MaterialTheme.typography.bodySmall.merge(CodeStyle),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 3,
          overflow = TextOverflow.Ellipsis,
        )
      }
      if (reachable && item.open) TextButton(onClick = { uri.openUri(item.url) }) { Text("Open") }
      if (file && item.open) TextButton(onClick = { pane = true }, modifier = Modifier.testTag("preview-open")) { Text("Open") }
    }
  }
  if (pane) PreviewPane(item.url, item.label, onDismiss = { pane = false })
}

/** http(s) links to somewhere other than the Hermes host's loopback. */
internal fun isPhoneReachable(url: String): Boolean {
  if (!url.startsWith("https://") && !url.startsWith("http://")) return false
  val host = url.substringAfter("://").substringBefore('/').substringBefore(':').lowercase()
  return host.isNotEmpty() && host != "localhost" && !host.startsWith("127.") && host != "0.0.0.0" && host != "[::1]"
}

/**
 * A manage_connections operation. The phone can open sign-in links, skip a connection and
 * Continue; approving an install happens on the desktop, since it can run code and carries secrets.
 */
@Composable
fun ConnectionCard(item: TranscriptItem.Connection, actions: TranscriptActions, modifier: Modifier = Modifier) {
  val uri = LocalUriHandler.current
  Card(
    colors = CardDefaults.cardColors(
      containerColor = if (item.settled) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.tertiaryContainer,
      contentColor = if (item.settled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onTertiaryContainer,
    ),
    shape = MaterialTheme.shapes.extraLarge,
    modifier = modifier.fillMaxWidth().testTag("connection-card"),
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      CardHeader(R.drawable.ic_cable, if (item.settled) "Connections" else "Hermes needs connections")
      item.targets.forEach { target -> ConnectionRow(target, settled = item.settled, onOpen = { uri.openUri(it) }, onSkip = { actions.onConnection(item.opId, listOf(target.name), false) }) }
      if (!item.settled) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.align(Alignment.End)) {
          FilledTonalButton(onClick = { actions.onConnection(item.opId, emptyList(), true) }, modifier = Modifier.testTag("connection-continue")) { Text("Continue") }
        }
      }
    }
  }
}

@Composable
private fun ConnectionRow(target: ConnectionTarget, settled: Boolean, onOpen: (String) -> Unit, onSkip: () -> Unit) {
  val done = target.state in setOf("connected", "skipped", "failed", "expired", "not_connected")
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Icon(
        painterResource(
          when (target.state) {
            "connected" -> R.drawable.ic_check_circle
            "failed", "expired" -> R.drawable.ic_error
            "skipped", "not_connected" -> R.drawable.ic_cancel
            else -> R.drawable.ic_radio_button_unchecked
          },
        ),
        target.state,
        Modifier.size(18.dp),
      )
      Text("${humanize(target.action)} ${target.name}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
      Text(target.state.replace('_', ' '), style = MaterialTheme.typography.labelSmall)
    }
    (target.instructions ?: target.detail)?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 26.dp)) }
    if (!settled && !done) {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(start = 18.dp)) {
        target.connectUrl?.let { url -> TextButton(onClick = { onOpen(url) }) { Text("Sign in") } }
        TextButton(onClick = onSkip) { Text("Skip") }
      }
    }
  }
}

/** Lines the agent printed during a turn, folded to the last one. */
@Composable
fun ActivityCard(item: TranscriptItem.Activity, modifier: Modifier = Modifier) {
  var open by rememberSaveable(item.key) { mutableStateOf(false) }
  Column(
    modifier
      .fillMaxWidth()
      .clickable(role = Role.Button, onClickLabel = if (open) "Hide activity" else "Show activity") { open = !open }
      .padding(vertical = 4.dp)
      .animateContentSize()
      .testTag("activity-card"),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Icon(painterResource(R.drawable.ic_info), null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
      Text(
        if (open) "Activity" else item.lines.last(),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
      if (item.lines.size > 1) Text("${item.lines.size}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    AnimatedVisibility(open) {
      SelectionContainer {
        Text(
          item.lines.joinToString("\n"),
          style = MaterialTheme.typography.bodySmall.merge(CodeStyle),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(start = 24.dp, top = 4.dp).heightIn(max = 240.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()),
        )
      }
    }
  }
}

/** Notes between messages: info, memory updates, model switches, fallbacks, warnings, errors. */
@Composable
fun NoticeRow(item: TranscriptItem.Notice, modifier: Modifier = Modifier) {
  val colors = MaterialTheme.colorScheme
  val (icon, tint) = when (item.tone) {
    NoticeTone.Error -> R.drawable.ic_error to colors.error
    NoticeTone.Warning -> R.drawable.ic_warning to colors.tertiary
    NoticeTone.Memory -> R.drawable.ic_bookmark_added to colors.primary
    NoticeTone.Fallback -> R.drawable.ic_swap_horiz to colors.tertiary
    NoticeTone.Model -> R.drawable.ic_network_intelligence to colors.primary
    NoticeTone.Info -> null to Color.Unspecified
  }
  Row(
    modifier.fillMaxWidth().padding(horizontal = 16.dp).semantics(mergeDescendants = true) {
      contentDescription = (if (item.tone == NoticeTone.Error) "Error: " else "") + item.text
    },
    horizontalArrangement = Arrangement.Center,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (icon != null) Icon(painterResource(icon), null, Modifier.size(16.dp), tint = tint)
    Text(
      item.text,
      style = MaterialTheme.typography.labelLarge,
      color = if (item.tone == NoticeTone.Error) colors.error else colors.onSurfaceVariant,
      modifier = Modifier.padding(start = 6.dp),
    )
  }
}
