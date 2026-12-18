package io.github.rashkash103.hermes.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.model.rememberMarkdownState
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.ToolStatus
import io.github.rashkash103.hermes.data.TranscriptItem
import io.github.rashkash103.hermes.ui.theme.CodeStyle
import java.util.Locale

/** Renders one transcript row. */
@Composable
fun TranscriptRow(
  item: TranscriptItem,
  onAnswer: (promptId: String, generation: Long, answer: String) -> Unit,
  modifier: Modifier = Modifier,
) {
  when (item) {
    is TranscriptItem.User -> UserMessage(item, modifier)
    is TranscriptItem.Assistant -> AssistantMessage(item, modifier)
    is TranscriptItem.Thinking -> ThinkingBlock(item, modifier)
    is TranscriptItem.Tool -> ToolCard(item, modifier)
    is TranscriptItem.Question -> QuestionCard(item, onAnswer, modifier)
    is TranscriptItem.Approval -> ApprovalCard(item, modifier)
    is TranscriptItem.ScheduledDelivery -> DeliveryCard(item, modifier)
    is TranscriptItem.Notice -> NoticeRow(item, modifier)
  }
}

@Composable
fun UserMessage(item: TranscriptItem.User, modifier: Modifier = Modifier) {
  Box(modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
    Surface(
      color = MaterialTheme.colorScheme.primaryContainer,
      contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
      shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 24.dp, bottomEnd = 6.dp),
      modifier = Modifier
        .widthIn(max = 520.dp)
        .padding(start = 48.dp)
        .semantics { if (item.pending) stateDescription = "Sending" },
    ) {
      SelectionContainer {
        Text(
          item.text,
          style = MaterialTheme.typography.bodyLarge,
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
          color = if (item.pending) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f) else Color.Unspecified,
        )
      }
    }
  }
}

@Composable
fun AssistantMessage(item: TranscriptItem.Assistant, modifier: Modifier = Modifier) {
  Column(modifier.fillMaxWidth().testTag("assistant-message")) {
    val state = rememberMarkdownState(item.text, retainState = true, immediate = true)
    SelectionContainer {
      Markdown(state, modifier = Modifier.fillMaxWidth())
    }
    if (item.interrupted) {
      Text(
        "Stopped",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
      )
    }
  }
}

@Composable
fun ThinkingBlock(item: TranscriptItem.Thinking, modifier: Modifier = Modifier) {
  var expanded by rememberSaveable(item.key) { mutableStateOf(false) }
  Surface(
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    shape = MaterialTheme.shapes.large,
    modifier = modifier.fillMaxWidth(),
  ) {
    Column(
      Modifier
        .clickable(role = Role.Button, onClickLabel = if (expanded) "Collapse" else "Expand") { expanded = !expanded }
        .padding(horizontal = 16.dp, vertical = 12.dp)
        .animateContentSize(),
    ) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(R.drawable.ic_psychology), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.tertiary)
        Text(
          if (item.streaming) "Thinking…" else "Thought",
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.weight(1f),
        )
        ExpandIcon(expanded)
      }
      Text(
        item.text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = if (expanded) Int.MAX_VALUE else 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 6.dp),
      )
    }
  }
}

@Composable
private fun ExpandIcon(expanded: Boolean) {
  val rotation by animateFloatAsState(if (expanded) 180f else 0f, label = "expand")
  Icon(painterResource(R.drawable.ic_expand_more), null, Modifier.size(20.dp).rotate(rotation))
}

/** A tool call: name, what it is doing, and its output on demand. */
@Composable
fun ToolCard(item: TranscriptItem.Tool, modifier: Modifier = Modifier) {
  var expanded by rememberSaveable(item.key) { mutableStateOf(false) }
  val colors = MaterialTheme.colorScheme
  val (badgeColor, onBadge) = when (item.status) {
    ToolStatus.Failed -> colors.errorContainer to colors.onErrorContainer
    ToolStatus.Succeeded -> colors.secondaryContainer to colors.onSecondaryContainer
    else -> colors.tertiaryContainer to colors.onTertiaryContainer
  }
  val statusLabel = when (item.status) {
    ToolStatus.Generating -> "Preparing"
    ToolStatus.Running -> "Running"
    ToolStatus.Succeeded -> "Done"
    ToolStatus.Failed -> "Failed"
  }
  Card(
    colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer),
    shape = MaterialTheme.shapes.large,
    modifier = modifier.fillMaxWidth().testTag("tool-card"),
  ) {
    Column(
      Modifier
        .clickable(enabled = item.output != null, role = Role.Button, onClickLabel = if (expanded) "Hide output" else "Show output") {
          expanded = !expanded
        }
        .padding(12.dp)
        .animateContentSize(),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.semantics(mergeDescendants = true) { stateDescription = statusLabel },
      ) {
        Box(
          Modifier
            .size(40.dp)
            .clip(
              when (item.status) {
                ToolStatus.Failed -> MaterialShapes.Burst.toShape()
                ToolStatus.Succeeded -> MaterialShapes.Cookie6Sided.toShape()
                else -> MaterialShapes.Circle.toShape()
              },
            )
            .background(badgeColor),
          contentAlignment = Alignment.Center,
        ) {
          when (item.status) {
            ToolStatus.Generating, ToolStatus.Running ->
              LoadingIndicator(Modifier.size(36.dp), color = onBadge)
            ToolStatus.Succeeded -> Icon(painterResource(R.drawable.ic_terminal), null, Modifier.size(20.dp), tint = onBadge)
            ToolStatus.Failed -> Icon(painterResource(R.drawable.ic_error), null, Modifier.size(20.dp), tint = onBadge)
          }
        }
        Column(Modifier.weight(1f)) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
              humanize(item.name),
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.SemiBold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f, fill = false),
            )
            item.durationSeconds?.let {
              Text(
                "  ·  " + formatDuration(it),
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant,
              )
            }
          }
          val detail = item.summary.ifEmpty { if (item.status == ToolStatus.Generating) "Preparing…" else "" }
          if (detail.isNotEmpty()) {
            Text(
              detail,
              style = MaterialTheme.typography.bodySmall.merge(CodeStyle),
              color = colors.onSurfaceVariant,
              maxLines = if (expanded) 6 else 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
        if (item.output != null) ExpandIcon(expanded)
      }
      AnimatedVisibility(expanded && item.output != null) {
        Surface(
          color = colors.surfaceContainerHighest,
          shape = MaterialTheme.shapes.medium,
          modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        ) {
          SelectionContainer {
            Text(
              item.output.orEmpty().take(MAX_OUTPUT),
              style = MaterialTheme.typography.bodySmall.merge(CodeStyle),
              modifier = Modifier
                .heightIn(max = 320.dp)
                .horizontalScroll(rememberScrollState())
                .padding(12.dp),
            )
          }
        }
      }
    }
  }
}

/** A question from the agent. Choices are buttons; free text is always allowed. */
@Composable
fun QuestionCard(
  item: TranscriptItem.Question,
  onAnswer: (String, Long, String) -> Unit,
  modifier: Modifier = Modifier,
) {
  var text by rememberSaveable(item.key) { mutableStateOf("") }
  Card(
    colors = CardDefaults.cardColors(
      containerColor = if (item.open) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainer,
      contentColor = if (item.open) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurface,
    ),
    shape = MaterialTheme.shapes.extraLarge,
    modifier = modifier.fillMaxWidth().testTag("question-card"),
  ) {
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(R.drawable.ic_help), null, Modifier.size(20.dp))
        Text(
          if (item.open) "Hermes is asking" else "Answered",
          style = MaterialTheme.typography.labelLarge,
        )
      }
      Text(item.question, style = MaterialTheme.typography.titleMedium)
      if (!item.open && !item.answer.isNullOrEmpty()) {
        Text(item.answer, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
      }
      if (item.open) {
        if (item.choices.isNotEmpty()) {
          FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item.choices.forEach { choice ->
              FilledTonalButton(onClick = { onAnswer(item.promptId, item.generation, choice) }) { Text(choice) }
            }
          }
        }
        OutlinedTextField(
          value = text,
          onValueChange = { text = it },
          placeholder = { Text(if (item.choices.isEmpty()) "Your answer" else "Or type an answer") },
          modifier = Modifier.fillMaxWidth().testTag("question-answer"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.align(Alignment.End)) {
          TextButton(onClick = { onAnswer(item.promptId, item.generation, "") }) { Text("Skip") }
          FilledTonalButton(
            onClick = { onAnswer(item.promptId, item.generation, text.trim()) },
            enabled = text.isNotBlank(),
          ) { Text("Answer") }
        }
      }
    }
  }
}

/** An approval request. Approving needs a biometric and arrives with the inbox (M3). */
@Composable
fun ApprovalCard(item: TranscriptItem.Approval, modifier: Modifier = Modifier) {
  Card(
    colors = CardDefaults.cardColors(
      containerColor = if (item.open) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainer,
      contentColor = if (item.open) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
    ),
    shape = MaterialTheme.shapes.extraLarge,
    modifier = modifier.fillMaxWidth().testTag("approval-card"),
  ) {
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(R.drawable.ic_gpp_maybe), null, Modifier.size(20.dp))
        Text(if (item.open) "Needs approval" else "Approval settled", style = MaterialTheme.typography.labelLarge)
      }
      if (item.description.isNotBlank()) Text(item.description, style = MaterialTheme.typography.bodyMedium)
      Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
      ) {
        SelectionContainer {
          Text(
            item.command,
            style = MaterialTheme.typography.bodyMedium.merge(CodeStyle),
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(12.dp),
          )
        }
      }
      if (item.open) {
        Text(
          "Approving from the phone comes in a later version. Answer it from another Hermes client for now.",
          style = MaterialTheme.typography.bodySmall,
        )
      }
    }
  }
}

@Composable
fun DeliveryCard(item: TranscriptItem.ScheduledDelivery, modifier: Modifier = Modifier) {
  Surface(
    color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    shape = MaterialTheme.shapes.extraLarge,
    modifier = modifier.fillMaxWidth(),
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(R.drawable.ic_schedule), null, Modifier.size(18.dp))
        Text(item.jobName, style = MaterialTheme.typography.labelLarge)
      }
      val state = rememberMarkdownState(item.text, retainState = true, immediate = true)
      Markdown(state)
    }
  }
}

@Composable
fun NoticeRow(item: TranscriptItem.Notice, modifier: Modifier = Modifier) {
  Row(
    modifier.fillMaxWidth().semantics(mergeDescendants = true) {
      contentDescription = (if (item.isError) "Error: " else "") + item.text
    },
    horizontalArrangement = Arrangement.Center,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (item.isError) {
      Icon(painterResource(R.drawable.ic_error), null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
    }
    Text(
      item.text,
      style = MaterialTheme.typography.labelLarge,
      color = if (item.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(start = 6.dp),
    )
  }
}

private const val MAX_OUTPUT = 20_000

/** `web_search` → `Web search`. */
fun humanize(name: String): String =
  name.replace('_', ' ').replace('.', ' ').trim().replaceFirstChar { it.titlecase(Locale.getDefault()) }

fun formatDuration(seconds: Double): String = when {
  seconds < 1 -> "${(seconds * 1000).toInt()} ms"
  seconds < 60 -> String.format(Locale.getDefault(), "%.1f s", seconds)
  else -> "${(seconds / 60).toInt()} min ${(seconds % 60).toInt()} s"
}
