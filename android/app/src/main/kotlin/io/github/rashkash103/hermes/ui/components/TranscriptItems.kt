package io.github.rashkash103.hermes.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.withStyle
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.model.rememberMarkdownState
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.ToolStatus
import io.github.rashkash103.hermes.data.TranscriptItem
import io.github.rashkash103.hermes.ui.artifacts.ArtifactBlocks
import io.github.rashkash103.hermes.ui.artifacts.ArtifactCard
import io.github.rashkash103.hermes.ui.artifacts.ReplyPart
import io.github.rashkash103.hermes.ui.artifacts.ToolArtifacts
import io.github.rashkash103.hermes.ui.theme.CodeStyle
import io.github.rashkash103.hermes.ui.thread.ApprovalAnswer
import java.util.Locale
import kotlinx.coroutines.delay

/** Renders one transcript row. */
@Composable
fun TranscriptRow(
  item: TranscriptItem,
  actions: TranscriptActions,
  modifier: Modifier = Modifier,
) {
  when (item) {
    is TranscriptItem.User -> UserMessage(
      item,
      modifier,
      onQueued = actions.onQueued,
      onWaiting = actions.onWaiting,
      onEdit = actions.onEdit?.takeIf { item.rowId != null && !item.steer && !item.pending }?.let { edit -> { edit(item) } },
      showActions = actions.messageActions,
      noReply = if (item.key == actions.unanswered) NoReply(actions.onCheck, actions.onResend?.takeIf { item.rowId != null }?.let { r -> { r(item) } }) else null,
    )
    is TranscriptItem.Assistant -> AssistantMessage(
      item,
      modifier,
      directives = DirectiveContext(actions.onSend, item.streaming, actions.turnEnds.size, remember(item.key) { MessageGallery() }),
      replyActions = if (item.key in actions.turnEnds) {
        ReplyActions(
          onRegenerate = actions.onRegenerate?.let { r -> { r(item.key) } },
          onBranch = actions.onBranch?.takeIf { item.rowId != null }?.let { b -> { b(item) } },
        )
      } else {
        null
      },
    )
    is TranscriptItem.Thinking -> ThinkingBlock(item, modifier)
    is TranscriptItem.Tool -> ToolArtifacts.of(item, actions.artifactVersions[item.key] ?: 1)
      ?.takeIf { item.key !in actions.supersededArtifacts }
      ?.let { ArtifactCard(it, modifier) }
      ?: io.github.rashkash103.hermes.data.ProgressConclusion.of(item)?.let { io.github.rashkash103.hermes.ui.progress.ProgressConclusionCard(it, modifier) }
      ?: io.github.rashkash103.hermes.ui.artifacts.PreviewCalls.of(item)?.let { PreviewCard(it, modifier) }
      ?: ToolCard(item, modifier, onReviewMemory = actions.onReviewMemory, onWatchDesktop = actions.onWatchDesktop)
    is TranscriptItem.Question -> QuestionCard(item, actions.onAnswer, modifier)
    is TranscriptItem.Approval -> ApprovalCard(item, actions.approvals[item.promptId], { c, kept -> actions.onApprove(item, c, kept) }, modifier)
    is TranscriptItem.CommandResult -> CommandResultCard(item, modifier)
    is TranscriptItem.ValueRequest -> ValueRequestCard(item, actions.approvals[item.requestId], { actions.onValue(item, it) }, modifier)
    is TranscriptItem.ScheduledDelivery -> DeliveryCard(item, modifier)
    is TranscriptItem.Notice -> NoticeRow(item, modifier)
    is TranscriptItem.TurnFailure -> TurnFailureCard(item, actions, modifier)
    is TranscriptItem.Subagents -> SubagentsCard(item, modifier, actions.onOpenSubagent, actions.onStopSubagent)
    is TranscriptItem.MixtureOfAgents -> MixtureCard(item, modifier)
    is TranscriptItem.PluginCard -> PluginCardView(item, actions.pluginState, modifier, DirectiveContext(actions.onSend, false, actions.turnEnds.size))
    is TranscriptItem.SideResult -> SideResultCard(item, modifier)
    is TranscriptItem.Preview -> PreviewCard(item, modifier)
    is TranscriptItem.Connection -> ConnectionCard(item, actions, modifier)
    is TranscriptItem.Activity -> ActivityCard(item, modifier)
  }
}

@Composable
fun UserMessage(
  item: TranscriptItem.User,
  modifier: Modifier = Modifier,
  onQueued: (key: String, retry: Boolean) -> Unit = { _, _ -> },
  onEdit: (() -> Unit)? = null,
  noReply: NoReply? = null,
  onWaiting: (key: String, steer: Boolean) -> Unit = { _, _ -> },
  /** Copy and Edit under it from the start, Edit greyed until [onEdit] is there to use. */
  showActions: Boolean = false,
) {
  Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
    if (item.steer) {
      Text("Steered the run", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 2.dp, end = 8.dp))
    }
    if (item.images.isNotEmpty()) SentPictures(item.images, faded = item.pending, modifier = Modifier.padding(start = 48.dp, bottom = if (item.text.isEmpty()) 0.dp else 4.dp))
    if (item.text.isNotEmpty()) Surface(
      color = MaterialTheme.colorScheme.primaryContainer,
      contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
      shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 24.dp, bottomEnd = 6.dp),
      modifier = Modifier
        .widthIn(max = 520.dp)
        .padding(start = 48.dp)
        .semantics { if (item.pending) stateDescription = if (item.queued) "Waiting to send" else if (item.waiting) "Waiting for the run to end" else "Sending" },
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
    if (item.queued) QueuedNote(item, onQueued)
    if (item.waiting) WaitingNote(item, onWaiting)
    item.steerNote?.let {
      Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp, end = 8.dp).testTag("steer-note"))
    }
    noReply?.let { NoReplyNote(it) }
    Reactions(item.reactions, alignEnd = true)
    if ((onEdit != null || showActions) && item.text.isNotEmpty()) {
      Row {
        CopyButton(item.text)
        if (!item.steer) SmallAction(R.drawable.ic_edit, "Edit this message", "message-edit", onEdit)
      }
    }
  }
}

/** Where pictures in the user's messages come from; none in previews, which then show placeholders. */
val LocalChatImages = androidx.compose.runtime.staticCompositionLocalOf<io.github.rashkash103.hermes.data.ChatImages?> { null }

/** The pictures a message carried, above its text: each opens full screen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SentPictures(refs: List<String>, faded: Boolean, modifier: Modifier = Modifier) {
  var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Int?>(null) }
  val images = LocalChatImages.current
  val size = if (refs.size == 1) 220.dp else 132.dp
  androidx.compose.foundation.layout.FlowRow(
    modifier.widthIn(max = 520.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    refs.forEachIndexed { i, ref ->
      Picture(
        ref,
        Modifier.size(size).clip(RoundedCornerShape(20.dp)).alpha(if (faded) 0.7f else 1f)
          .clickable(onClickLabel = "Open the picture") { open = i }
          .testTag("sent-picture"),
        description = if (refs.size == 1) "Picture you sent" else "Picture ${i + 1} of ${refs.size} you sent",
      )
    }
  }
  open?.let { start ->
    ImageViewer(
      count = refs.size,
      start = start,
      describe = { i -> if (refs.size == 1) "Picture you sent" else "Picture ${i + 1} of ${refs.size} you sent" },
      load = { i -> images?.load(refs[i], io.github.rashkash103.hermes.data.ChatImages.FULL_SIDE)?.asImageBitmap() },
      onDismiss = { open = null },
    )
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Picture(
  ref: String,
  modifier: Modifier,
  description: String,
  fit: Boolean = false,
  maxSide: Int = io.github.rashkash103.hermes.data.ChatImages.THUMB_SIDE,
) {
  val images = LocalChatImages.current
  var bitmap by remember(ref, maxSide) { mutableStateOf(images?.peek(ref, maxSide)?.asImageBitmap()) }
  var missing by remember(ref, maxSide) { mutableStateOf(images == null) }
  if (images != null && bitmap == null) {
    LaunchedEffect(ref, maxSide) {
      val b = images.load(ref, maxSide)
      bitmap = b?.asImageBitmap()
      missing = b == null
    }
  }
  val colors = MaterialTheme.colorScheme
  val shown = bitmap
  if (shown != null) {
    androidx.compose.foundation.Image(
      shown,
      contentDescription = description,
      contentScale = if (fit) androidx.compose.ui.layout.ContentScale.Fit else androidx.compose.ui.layout.ContentScale.Crop,
      modifier = if (fit) modifier.aspectRatio(shown.width.toFloat() / shown.height) else modifier,
    )
  } else {
    Box(modifier.background(colors.surfaceContainerHigh).semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
      if (missing) {
        Icon(painterResource(R.drawable.ic_image), "Couldn't load the picture", Modifier.size(32.dp), tint = colors.onSurfaceVariant)
      } else {
        LoadingIndicator(Modifier.size(40.dp))
      }
    }
  }
}

/** What to offer under a message the thread stopped without answering. */
class NoReply(val onCheck: (() -> Unit)?, val onResend: (() -> Unit)?)

/** The thread went quiet after this message (a restart mid-turn, say): look again or send it again. */
@Composable
private fun NoReplyNote(noReply: NoReply) {
  val colors = MaterialTheme.colorScheme
  Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp, end = 8.dp).testTag("no-reply")) {
    Icon(painterResource(R.drawable.ic_error), null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
    Text("  No reply", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
  }
  Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    noReply.onCheck?.let { TextButton(onClick = it, modifier = Modifier.testTag("no-reply-check")) { Text("Check") } }
    noReply.onResend?.let { TextButton(onClick = it, modifier = Modifier.testTag("no-reply-resend")) { Text("Send again") } }
  }
}

/** The key of the user's last message when the thread stopped without a word after it. */
fun unanswered(items: List<TranscriptItem>, running: Boolean): String? {
  if (running) return null
  val last = items.lastOrNull() as? TranscriptItem.User ?: return null
  return last.key.takeIf { !last.pending && !last.queued && !last.steer }
}

/** Reads replies aloud on the phone; null where that isn't offered (previews, tests). */
val LocalReadAloud = androidx.compose.runtime.staticCompositionLocalOf<io.github.rashkash103.hermes.data.ReadAloud?> { null }

/** Read aloud, or Stop while this reply is the one being read. */
@Composable
private fun ReadAloudButton(item: TranscriptItem.Assistant) {
  val reader = LocalReadAloud.current ?: return
  val speaking by reader.speaking.collectAsState()
  val on = speaking == item.key
  SmallAction(
    if (on) R.drawable.ic_stop_filled else R.drawable.ic_volume_up,
    if (on) "Stop reading" else "Read aloud",
    "reply-read-aloud",
  ) { reader.toggle(item.key, item.text) }
}

/** What the end of a reply offers: Copy always, Regenerate and Branch when Hermes is idle. */
class ReplyActions(val onRegenerate: (() -> Unit)?, val onBranch: (() -> Unit)?)

@Composable
private fun SmallAction(icon: Int, description: String, tag: String, onClick: (() -> Unit)?) {
  // Drawn even while it can't be used (the thread still loading, Hermes working), so the row never
  // grows under the reader when it can.
  androidx.compose.material3.IconButton(onClick = { onClick?.invoke() }, enabled = onClick != null, modifier = Modifier.size(36.dp).testTag(tag)) {
    Icon(
      painterResource(icon), description, Modifier.size(18.dp),
      tint = MaterialTheme.colorScheme.onSurfaceVariant.let { if (onClick != null) it else it.copy(alpha = 0.38f) },
    )
  }
}

@Composable
private fun CopyButton(text: String) {
  val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
  SmallAction(R.drawable.ic_content_copy, "Copy", "message-copy") {
    clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
  }
}

/** Under an outbox message: that it waits for the phone to be online, or why it was refused. */
/** A message waiting in Hermes' queue behind the running turn: it runs next, unless steered in or taken back. */
@Composable
private fun WaitingNote(item: TranscriptItem.User, onWaiting: (key: String, steer: Boolean) -> Unit) {
  val colors = MaterialTheme.colorScheme
  Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp, end = 8.dp).testTag("waiting-note")) {
    Icon(painterResource(R.drawable.ic_schedule), null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
    Text("  Runs after this turn", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
  }
  Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    androidx.compose.material3.TextButton(onClick = { onWaiting(item.key, false) }, modifier = Modifier.testTag("waiting-withdraw")) { Text("Take back") }
    androidx.compose.material3.TextButton(onClick = { onWaiting(item.key, true) }, modifier = Modifier.testTag("waiting-steer")) { Text("Steer in now") }
  }
}

@Composable
private fun QueuedNote(item: TranscriptItem.User, onQueued: (key: String, retry: Boolean) -> Unit) {
  val colors = MaterialTheme.colorScheme
  val error = item.queuedError
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier.padding(top = 4.dp, end = 8.dp).testTag("queued-note"),
  ) {
    Icon(
      painterResource(if (error == null) R.drawable.ic_schedule else R.drawable.ic_error),
      null,
      Modifier.size(14.dp),
      tint = if (error == null) colors.onSurfaceVariant else colors.error,
    )
    Text(
      if (error == null) "  Sends when you're back online" else "  Not sent: $error",
      style = MaterialTheme.typography.labelSmall,
      color = if (error == null) colors.onSurfaceVariant else colors.error,
    )
  }
  if (error != null) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      androidx.compose.material3.TextButton(onClick = { onQueued(item.key, false) }, modifier = Modifier.testTag("queued-drop")) { Text("Remove") }
      androidx.compose.material3.TextButton(onClick = { onQueued(item.key, true) }, modifier = Modifier.testTag("queued-retry")) { Text("Try again") }
    }
  }
}

@Composable
fun AssistantMessage(
  item: TranscriptItem.Assistant,
  modifier: Modifier = Modifier,
  replyActions: ReplyActions? = null,
  directives: DirectiveContext = DirectiveContext(streaming = item.streaming),
) {
  Column(modifier.fillMaxWidth().testTag("assistant-message")) {
    val parts = remember(item.text) { ArtifactBlocks.split(item.text) }
    if (parts.size == 1 && parts[0] is ReplyPart.Text) {
      val state = rememberMarkdownState(item.text, retainState = true, immediate = true)
      AskableSelection {
        Markdown(state, modifier = Modifier.fillMaxWidth())
      }
    } else {
      parts.forEachIndexed { i, part ->
        // Splitting took the blank line between text and a card; the card's own margin is 4 dp.
        if (i > 0 && (part is ReplyPart.Text) != (parts[i - 1] is ReplyPart.Text)) Spacer(Modifier.height(8.dp))
        when (part) {
          is ReplyPart.Text -> {
            val state = rememberMarkdownState(part.markdown, retainState = true, immediate = true)
            AskableSelection { Markdown(state, modifier = Modifier.fillMaxWidth()) }
          }
          is ReplyPart.Block -> ArtifactCard(part.artifact)
          is ReplyPart.Directive -> ReplyDirective(part.directive, directives, Modifier.padding(vertical = 4.dp))
        }
      }
    }
    // The pull requests the reply links to, once it's whole: as cards, read by Hermes.
    if (!item.streaming) PullRequestCards(item.text)
    if (item.interrupted) {
      Text(
        "Stopped",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
      )
    }
    Reactions(item.reactions, alignEnd = false)
    if (replyActions != null) {
      Row(Modifier.padding(top = 2.dp)) {
        CopyButton(item.text)
        ReadAloudButton(item)
        SmallAction(R.drawable.ic_refresh, "Ask again", "reply-regenerate", replyActions.onRegenerate)
        SmallAction(R.drawable.ic_alt_route, "Branch from here", "reply-branch", replyActions.onBranch)
      }
    }
  }
}

/**
 * The replies that end a turn: the last text of the reply before each of the user's messages,
 * and the last one in the thread once Hermes is done.
 */
fun turnEnds(items: List<TranscriptItem>, running: Boolean): Set<String> {
  val ends = HashSet<String>()
  var last: String? = null
  for (item in items) {
    when {
      item is TranscriptItem.User && !item.steer -> {
        last?.let(ends::add)
        last = null
      }
      item is TranscriptItem.Assistant -> last = item.key
    }
  }
  if (!running) last?.let(ends::add)
  return ends
}

/**
 * The model's reasoning, like Claude's thinking block: while it streams, the newest lines scroll
 * past under a live timer; once done it folds to "Thought for 12s" and opens to the full text.
 */
@Composable
fun ThinkingBlock(item: TranscriptItem.Thinking, modifier: Modifier = Modifier, now: () -> Long = System::currentTimeMillis) {
  var expanded by rememberSaveable(item.key) { mutableStateOf(false) }
  val colors = MaterialTheme.colorScheme
  val label = when {
    item.streaming -> "Thinking"
    item.durationMillis != null -> "Thought for ${formatThinkingDuration(item.durationMillis)}"
    else -> "Thought"
  }
  Surface(
    color = colors.surfaceContainerLow,
    shape = MaterialTheme.shapes.large,
    modifier = modifier.fillMaxWidth().testTag("thinking"),
  ) {
    Column(Modifier.animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
          .fillMaxWidth()
          .clickable(role = Role.Button, onClickLabel = if (expanded) "Hide thinking" else "Show thinking") { expanded = !expanded }
          .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
          .padding(horizontal = 16.dp, vertical = 12.dp),
      ) {
        if (item.streaming) {
          LoadingIndicator(Modifier.size(20.dp))
        } else {
          Icon(painterResource(R.drawable.ic_psychology), null, Modifier.size(20.dp), tint = colors.tertiary)
        }
        if (item.streaming) {
          ShimmerText(label, MaterialTheme.typography.labelLarge, base = colors.onSurfaceVariant, highlight = colors.tertiary)
        } else {
          Text(label, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
        }
        if (item.streaming && item.startedAt != null) {
          val elapsed by produceState(0L, item.startedAt) {
            while (true) {
              value = now() - item.startedAt
              delay(1_000)
            }
          }
          Text(
            formatThinkingDuration(elapsed),
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant.copy(alpha = 0.7f),
          )
        }
        Spacer(Modifier.weight(1f))
        ExpandIcon(expanded)
      }
      when {
        expanded -> SelectionContainer {
          Text(
            item.text,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp).testTag("thinking-text"),
          )
        }
        item.streaming -> LiveTail(item.text)
      }
    }
  }
}

/**
 * Text with a highlight sweeping across it, to show work in progress. Compose follows the system's
 * animation scale, so with animations off it holds still.
 */
@Composable
private fun ShimmerText(text: String, style: TextStyle, base: Color, highlight: Color) {
  val progress by rememberInfiniteTransition(label = "shimmer").animateFloat(
    initialValue = -1f,
    targetValue = 2f,
    animationSpec = infiniteRepeatable(tween(durationMillis = 1600, easing = LinearEasing)),
    label = "shimmer-progress",
  )
  var width by remember { mutableFloatStateOf(1f) }
  val x = progress * width
  val brush = Brush.linearGradient(
    colors = listOf(base, highlight, base),
    start = Offset(x - width * 0.4f, 0f),
    end = Offset(x + width * 0.4f, 0f),
  )
  Text(
    text,
    style = style.copy(brush = brush),
    modifier = Modifier.onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }.testTag("thinking-shimmer"),
  )
}

/** The newest few lines of streaming reasoning, fading out at the top. */
@Composable
private fun LiveTail(text: String) {
  val scroll = rememberScrollState()
  LaunchedEffect(text.length) { scroll.scrollTo(scroll.maxValue) }
  Text(
    text,
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier
      .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
      .heightIn(max = 84.dp)
      .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
      .drawWithContent {
        drawContent()
        if (scroll.value > 0) {
          drawRect(Brush.verticalGradient(0f to Color.Transparent, 0.45f to Color.Black), blendMode = BlendMode.DstIn)
        }
      }
      .verticalScroll(scroll, enabled = false)
      .testTag("thinking-tail"),
  )
}

/** "1s", "42s", "2m 5s". */
internal fun formatThinkingDuration(millis: Long): String {
  val seconds = (millis / 1000).coerceAtLeast(1)
  return if (seconds < 60) "${seconds}s" else "${seconds / 60}m ${seconds % 60}s"
}

@Composable
internal fun ExpandIcon(expanded: Boolean) {
  val rotation by animateFloatAsState(if (expanded) 180f else 0f, label = "expand")
  Icon(painterResource(R.drawable.ic_expand_more), null, Modifier.size(20.dp).rotate(rotation))
}

/** A tool call: name, what it is doing, and its output on demand. */
/** Hermes' tools that work on its desktop (tools/computer_use_tool.py), which the Desktop screen shows. */
private val DESKTOP_TOOLS = setOf("computer_use")

@Composable
fun ToolCard(item: TranscriptItem.Tool, modifier: Modifier = Modifier, onReviewMemory: (() -> Unit)? = null, onWatchDesktop: (() -> Unit)? = null) {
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
        .clickable(enabled = item.output != null || item.diff != null, role = Role.Button, onClickLabel = if (expanded) "Hide output" else "Show output") {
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
          if (expanded && item.name == "terminal" && detail.isNotEmpty()) {
            // Opened: the whole command, one step per line.
            CommandBlock(detail, Modifier.padding(top = 4.dp))
          } else if (detail.isNotEmpty()) {
            Text(
              detail,
              style = MaterialTheme.typography.bodySmall.merge(CodeStyle),
              color = colors.onSurfaceVariant,
              maxLines = if (expanded) 6 else 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
        if (item.output != null || item.diff != null) ExpandIcon(expanded)
      }
      if (item.labels.isNotEmpty() || item.risk?.let { it.redacted || it.level !in QUIET_RISKS } == true) {
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier.padding(start = 52.dp, top = 8.dp),
        ) {
          item.risk?.takeIf { it.redacted || it.level !in QUIET_RISKS }?.let { risk ->
            val severe = risk.redacted || risk.level in SEVERE_RISKS
            ToolChip(
              if (risk.redacted) "Redacted" else "Risk: ${risk.level}",
              if (severe) colors.errorContainer else colors.tertiaryContainer,
              if (severe) colors.onErrorContainer else colors.onTertiaryContainer,
              R.drawable.ic_shield,
            )
          }
          item.labels.forEach { label -> ToolChip(listOfNotNull(label.emoji, label.text).joinToString(" "), colors.surfaceContainerHighest, colors.onSurfaceVariant, null) }
        }
      }
      item.progress?.let { progress ->
        Column(Modifier.padding(start = 52.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          val fraction = progress.fraction
          if (fraction != null) {
            LinearWavyProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().testTag("tool-progress"))
          } else {
            LinearWavyProgressIndicator(Modifier.fillMaxWidth().testTag("tool-progress"))
          }
          progress.message?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
      }
      if (onReviewMemory != null && stagedMemoryWrite(item)) {
        Row(Modifier.padding(start = 52.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
          Text("Waiting for you to approve it", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
          androidx.compose.material3.FilledTonalButton(
            onClick = onReviewMemory,
            shapes = androidx.compose.material3.ButtonDefaults.shapes(),
            modifier = Modifier.testTag("tool-review-memory"),
          ) { Text("Review") }
        }
      }
      // Hermes working on its desktop: watch it, never drive it, from here.
      if (onWatchDesktop != null && item.name in DESKTOP_TOOLS) {
        Row(Modifier.padding(start = 52.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
          Text(
            if (item.status == ToolStatus.Running || item.status == ToolStatus.Generating) "On Hermes' desktop now" else "On Hermes' desktop",
            style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f),
          )
          androidx.compose.material3.FilledTonalButton(
            onClick = onWatchDesktop,
            shapes = androidx.compose.material3.ButtonDefaults.shapes(),
            modifier = Modifier.testTag("tool-watch-desktop"),
          ) { Text("Watch") }
        }
      }
      item.imagePath?.let {
        Text("Image saved on the Hermes host: $it", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 52.dp, top = 6.dp))
      }
      AnimatedVisibility(expanded && item.diff != null) {
        DiffView(item.diff.orEmpty(), Modifier.padding(top = 12.dp))
      }
      AnimatedVisibility(expanded && item.output != null) {
        Surface(
          color = colors.surfaceContainerHighest,
          shape = MaterialTheme.shapes.medium,
          modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        ) {
          SelectionContainer {
            Text(
              item.output.orEmpty().take(MAX_OUTPUT) + if (item.truncated) "\n… (Hermes cut the output short)" else "",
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

@Composable
private fun ToolChip(text: String, container: Color, content: Color, icon: Int?) {
  Surface(color = container, contentColor = content, shape = MaterialTheme.shapes.small) {
    Row(Modifier.padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
      if (icon != null) Icon(painterResource(icon), null, Modifier.size(14.dp).padding(end = 2.dp))
      Text(text, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}

private val ansi = Regex("\u001B\\[[0-9;]*[A-Za-z]")

/** A unified diff with added and removed lines tinted. Hermes may colour it with ANSI codes; those are dropped. */
@Composable
fun DiffView(diff: String, modifier: Modifier = Modifier) {
  val colors = MaterialTheme.colorScheme
  val lines = remember(diff) { diff.replace(ansi, "").lines().take(MAX_DIFF_LINES) }
  Surface(color = colors.surfaceContainerHighest, shape = MaterialTheme.shapes.medium, modifier = modifier.fillMaxWidth().testTag("tool-diff")) {
    SelectionContainer {
      Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
        lines.forEach { line ->
          val (bg, fg) = when {
            line.startsWith("+++") || line.startsWith("---") -> Color.Transparent to colors.onSurfaceVariant
            line.startsWith("+") -> colors.primaryContainer to colors.onPrimaryContainer
            line.startsWith("-") -> colors.errorContainer to colors.onErrorContainer
            line.startsWith("@@") -> Color.Transparent to colors.tertiary
            else -> Color.Transparent to colors.onSurface
          }
          Text(line, style = MaterialTheme.typography.bodySmall.merge(CodeStyle), color = fg, softWrap = false, modifier = Modifier.background(bg).padding(horizontal = 12.dp))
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

/**
 * An approval request: the exact command, and Hermes' choices. Each answer needs biometrics,
 * which unlock the approval key that signs it for the bridge. A job card (Hermes 1.1: a routine
 * Hermes wants to schedule or change) shows its jobs instead, and a batch can keep only some.
 */
@Composable
fun ApprovalCard(
  item: TranscriptItem.Approval,
  answer: ApprovalAnswer? = null,
  onChoose: (String, List<Int>?) -> Unit = { _, _ -> },
  modifier: Modifier = Modifier,
) {
  // Every job starts kept, as on Hermes' own cards; unticking one leaves it out of the allow.
  var kept by rememberSaveable(item.key) { mutableStateOf(item.jobs.map { it.index }) }
  val batch = item.jobs.size > 1
  Card(
    colors = CardDefaults.cardColors(
      containerColor = if (item.open) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainer,
      contentColor = if (item.open) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurface,
    ),
    shape = MaterialTheme.shapes.extraLarge,
    modifier = modifier.fillMaxWidth().testTag("approval-card"),
  ) {
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(if (item.schedule) R.drawable.ic_schedule else R.drawable.ic_gpp_maybe), null, Modifier.size(20.dp))
        Text(
          when {
            item.open -> openTitle(item)
            answer?.choice != null && answer.error == null -> answeredLabel(answer.choice, item.schedule)
            else -> "Approval settled"
          },
          style = MaterialTheme.typography.labelLarge,
        )
      }
      val edit = remember(item.description) { if (item.approvalKind == "schedule_edit") io.github.rashkash103.hermes.data.RoutineEdit.parse(item.description) else null }
      if (edit != null) RoutineEditChanges(edit) else if (item.description.isNotBlank()) LongText(item.description, "approval-description")
      if (item.schedule) {
        // The command of a job card is a placeholder; its description and jobs say what runs and when.
        if (batch) {
          item.jobs.forEach { job ->
            val on = job.index in kept
            Row(
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier.fillMaxWidth().toggleable(on, enabled = item.open && answer?.sending != true, role = Role.Checkbox) {
                kept = if (it) (kept + job.index).sorted() else kept - job.index
              }.testTag("approval-job-${job.index}"),
            ) {
              Checkbox(on, onCheckedChange = null, enabled = item.open)
              Column(Modifier.padding(start = 8.dp)) {
                Text(job.name, style = MaterialTheme.typography.bodyMedium)
                if (job.summary.isNotBlank()) Text(job.summary, style = MaterialTheme.typography.bodySmall)
              }
            }
          }
          if (item.open) {
            Text(
              if (kept.isEmpty()) "Select at least one job to allow" else "${kept.size} of ${item.jobs.size} selected",
              style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("approval-jobs-count"),
            )
          }
        } else {
          item.jobs.singleOrNull()?.let { job ->
            Column {
              Text(job.name, style = MaterialTheme.typography.titleSmall)
              if (job.summary.isNotBlank()) Text(job.summary, style = MaterialTheme.typography.bodySmall)
            }
          }
        }
      } else {
        Surface(
          color = MaterialTheme.colorScheme.surfaceContainerLowest,
          contentColor = MaterialTheme.colorScheme.onSurface,
          shape = MaterialTheme.shapes.medium,
          modifier = Modifier.fillMaxWidth(),
        ) {
          CommandBlock(item.command)
        }
      }
      item.effect?.let { EffectLines(it) }
      if (item.runsOn == "device") {
        Text("Runs on your computer, outside Hermes' sandbox.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("approval-runs-on"))
      }
      item.why?.let { Text(it.replace("`", ""), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("approval-why")) }
      if (item.open) {
        ApprovalChoices(item, answer, allowBlocked = batch && kept.isEmpty()) { choice ->
          onChoose(choice, if (batch && choice != "deny") kept else null)
        }
      }
    }
  }
}

/** A job change, one field at a time: short values as before → after, long ones as the words that changed. */
@Composable
private fun RoutineEditChanges(edit: io.github.rashkash103.hermes.data.RoutineEdit) {
  Column(Modifier.testTag("routine-edit"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Text(edit.name, style = MaterialTheme.typography.titleSmall)
    edit.changes.forEach { change -> ChangedField(change) }
    edit.notes.forEach { Text(it.replaceFirstChar { c -> c.uppercase() }, style = MaterialTheme.typography.bodySmall) }
    edit.why.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
  }
}

@Composable
private fun ChangedField(change: io.github.rashkash103.hermes.data.RoutineEdit.Change) {
  val colors = MaterialTheme.colorScheme
  val short = change.before.length + change.after.length <= 60 && '\n' !in change.before + change.after
  var whole by rememberSaveable(change) { mutableStateOf(false) }
  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(change.label.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
    if (short) {
      Text(
        androidx.compose.ui.text.buildAnnotatedString {
          if (change.before.isNotEmpty()) {
            withStyle(androidx.compose.ui.text.SpanStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough, color = colors.onSurfaceVariant)) { append(change.before) }
            append("  →  ")
          }
          withStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)) { append(change.after.ifEmpty { "none" }) }
        },
        style = MaterialTheme.typography.bodyMedium,
      )
      return@Column
    }
    val runs = remember(change) { io.github.rashkash103.hermes.data.WordDiff.of(change.before, change.after) }
    val shown = if (whole) runs else remember(runs) { io.github.rashkash103.hermes.data.WordDiff.condensed(runs) }
    Surface(color = colors.surfaceContainerLowest, contentColor = colors.onSurface, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
      Text(
        androidx.compose.ui.text.buildAnnotatedString {
          shown.forEach { run ->
            when (run.kind) {
              io.github.rashkash103.hermes.data.WordDiff.Kind.Same -> append(run.text)
              io.github.rashkash103.hermes.data.WordDiff.Kind.Removed -> withStyle(
                androidx.compose.ui.text.SpanStyle(
                  textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough,
                  background = colors.errorContainer, color = colors.onErrorContainer,
                ),
              ) { append(run.text) }
              io.github.rashkash103.hermes.data.WordDiff.Kind.Added -> withStyle(
                androidx.compose.ui.text.SpanStyle(background = colors.primaryContainer, color = colors.onPrimaryContainer, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
              ) { append(run.text) }
            }
          }
        },
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(12.dp).testTag("routine-diff"),
      )
    }
    if (shown != runs || whole) {
      androidx.compose.material3.TextButton(onClick = { whole = !whole }, modifier = Modifier.testTag("routine-diff-whole")) {
        Text(if (whole) "Show only the changes" else "Show the whole ${change.label}")
      }
    }
  }
}

/** Text that may run long: the first lines, and the rest on a tap. */
@Composable
private fun LongText(text: String, tag: String) {
  var open by rememberSaveable(text) { mutableStateOf(false) }
  var cut by remember(text) { mutableStateOf(false) }
  Column {
    Text(
      text,
      style = MaterialTheme.typography.bodyMedium,
      maxLines = if (open) Int.MAX_VALUE else 8,
      overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
      onTextLayout = { if (!open) cut = it.hasVisualOverflow },
      modifier = Modifier.testTag(tag),
    )
    if (cut || open) {
      androidx.compose.material3.TextButton(onClick = { open = !open }) { Text(if (open) "Show less" else "Show all") }
    }
  }
}

private fun openTitle(item: TranscriptItem.Approval) = when {
  item.approvalKind == "schedule_edit" -> "Change this job?"
  item.schedule -> if (item.jobs.size > 1) "Schedule these jobs?" else "Schedule this job?"
  else -> "Needs approval"
}

/** What a connector action does, as Hermes read it: to whom, from which account, and whether it can be undone. */
@Composable
private fun EffectLines(effect: TranscriptItem.ApprovalEffect) {
  val who = effect.recipients.joinToString(", ").ifBlank { "recipients not read by Hermes" }
  Column(Modifier.testTag("approval-effect"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(
      when (effect.action) {
        "draft" -> "Draft for $who"
        "delete" -> "Deletes in $who"
        else -> "Sends to $who"
      },
      style = MaterialTheme.typography.bodyMedium,
    )
    Text("Acts as ${effect.account ?: "the signed-in account"}", style = MaterialTheme.typography.bodySmall)
    if (effect.unreadable.isNotEmpty()) Text("Not read by Hermes: ${effect.unreadable.joinToString(", ")}", style = MaterialTheme.typography.bodySmall)
    val undo = when (effect.reversible) {
      true -> "Can be undone."
      false -> "Can't be undone."
      null -> "Hermes can't tell whether this can be undone."
    }
    Text(if (effect.action == "draft") "Saved as a draft. Nothing is sent. $undo" else undo, style = MaterialTheme.typography.bodySmall)
  }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ApprovalChoices(item: TranscriptItem.Approval, answer: ApprovalAnswer?, allowBlocked: Boolean, onChoose: (String) -> Unit) {
  val choices = item.choices
  when {
    answer?.sending == true -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      LoadingIndicator(Modifier.size(32.dp))
      Text(if (answer.choice == "deny") "Denying…" else "Approving…", style = MaterialTheme.typography.bodyMedium)
    }
    answer?.choice != null && answer.error == null ->
      Text("Sent. Waiting for Hermes to go on…", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("approval-sent"))
    else -> {
      answer?.error?.let {
        io.github.rashkash103.hermes.ui.components.ErrorNote(it, tag = "approval-error")
      }
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Hermes lists what this request allows; the order here goes from narrowest to widest.
        if ("once" in choices) {
          Button(onClick = { onChoose("once") }, enabled = !allowBlocked, modifier = Modifier.testTag("approve-once")) {
            Text(if (item.schedule) "Allow" else "Allow once")
          }
        }
        if ("session" in choices) {
          FilledTonalButton(onClick = { onChoose("session") }, enabled = !allowBlocked, modifier = Modifier.testTag("approve-session")) {
            Text(if (item.schedule) "Allow new jobs in this thread" else "Allow in this thread")
          }
        }
        if ("always" in choices) {
          OutlinedButton(onClick = { onChoose("always") }, enabled = !allowBlocked, modifier = Modifier.testTag("approve-always")) {
            Text(if (item.schedule) "Always allow new jobs" else "Always allow")
          }
        }
        if ("deny" in choices) {
          OutlinedButton(onClick = { onChoose("deny") }, modifier = Modifier.testTag("approve-deny")) { Text(if (item.schedule) "Don't allow" else "Deny") }
        }
      }
      Text("You'll confirm with your biometrics.", style = MaterialTheme.typography.bodySmall)
    }
  }
}

/**
 * Hermes asks for a sudo password or a secret. The value is typed here, hidden, and sent once
 * biometrics unlock the approval key; it never goes over the socket.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ValueRequestCard(
  item: TranscriptItem.ValueRequest,
  answer: ApprovalAnswer? = null,
  onAnswer: (String?) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val sudo = item.kind == TranscriptItem.ValueRequest.Kind.Sudo
  var value by remember(item.key) { mutableStateOf("") }
  var shown by remember(item.key) { mutableStateOf(false) }
  val sent = answer?.choice != null && answer.error == null && !answer.sending
  Card(
    colors = CardDefaults.cardColors(
      containerColor = if (item.open) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainer,
      contentColor = if (item.open) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurface,
    ),
    shape = MaterialTheme.shapes.extraLarge,
    modifier = modifier.fillMaxWidth().testTag("value-card"),
  ) {
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(R.drawable.ic_key), null, Modifier.size(20.dp))
        Text(
          when {
            item.open && sudo -> "Needs your sudo password"
            item.open -> "Needs a secret"
            answer?.choice == "skip" -> "Skipped"
            sent -> "Sent"
            else -> "Request settled"
          },
          style = MaterialTheme.typography.labelLarge,
        )
      }
      if (sudo) {
        Surface(
          color = MaterialTheme.colorScheme.surfaceContainerLowest,
          contentColor = MaterialTheme.colorScheme.onSurface,
          shape = MaterialTheme.shapes.medium,
          modifier = Modifier.fillMaxWidth(),
        ) { CommandBlock(item.command.ifBlank { "(no command given)" }) }
      } else {
        Text(item.envVar, style = MaterialTheme.typography.titleMedium.merge(CodeStyle))
        if (item.prompt.isNotBlank()) Text(item.prompt, style = MaterialTheme.typography.bodyMedium)
        Text("Hermes saves it to its .env. The model never sees it.", style = MaterialTheme.typography.bodySmall)
      }
      if (!item.open) return@Column
      when {
        answer?.sending == true -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          LoadingIndicator(Modifier.size(32.dp))
          Text(if (answer.choice == "skip") "Skipping…" else "Sending…", style = MaterialTheme.typography.bodyMedium)
        }
        sent -> Text("Sent. Waiting for Hermes to go on…", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("value-sent"))
        else -> {
          answer?.error?.let {
            io.github.rashkash103.hermes.ui.components.ErrorNote(it, tag = "value-error")
          }
          OutlinedTextField(
            value = value,
            onValueChange = { value = it },
            label = { Text(if (sudo) "Sudo password" else "Value") },
            singleLine = true,
            visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            trailingIcon = {
              IconButton(onClick = { shown = !shown }) {
                Icon(painterResource(R.drawable.ic_visibility), if (shown) "Hide" else "Show")
              }
            },
            modifier = Modifier.fillMaxWidth().testTag("value-field"),
          )
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.align(Alignment.End)) {
            TextButton(onClick = { onAnswer(null) }, modifier = Modifier.testTag("value-skip")) { Text("Skip") }
            Button(
              onClick = {
                onAnswer(value)
                value = ""
              },
              enabled = value.isNotEmpty(),
              modifier = Modifier.testTag("value-send"),
            ) { Text("Send") }
          }
          Text("You'll confirm with your biometrics. It goes to Hermes through your bridge, which doesn't keep it.", style = MaterialTheme.typography.bodySmall)
        }
      }
    }
  }
}

/** What a slash command printed: its name, then the text as Hermes wrote it. */
@Composable
fun CommandResultCard(item: TranscriptItem.CommandResult, modifier: Modifier = Modifier) {
  Surface(
    color = if (item.isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainer,
    contentColor = if (item.isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
    shape = MaterialTheme.shapes.large,
    modifier = modifier.fillMaxWidth().testTag("command-result"),
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(if (item.isError) R.drawable.ic_error else R.drawable.ic_terminal), null, Modifier.size(18.dp))
        Text(item.command, style = MaterialTheme.typography.labelLarge.merge(CodeStyle), maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      SelectionContainer {
        Text(
          item.output.take(MAX_OUTPUT),
          style = if (item.isError) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall.merge(CodeStyle),
        )
      }
    }
  }
}

private fun answeredLabel(choice: String, schedule: Boolean = false) = when (choice) {
  "once" -> if (schedule) "Allowed" else "Allowed once"
  "session" -> "Allowed in this thread"
  "always" -> "Always allowed"
  else -> "Denied"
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

private const val MAX_OUTPUT = 20_000
private const val MAX_DIFF_LINES = 2_000

/** tool.output_risk levels not worth a badge, and those shown as errors. */
private val QUIET_RISKS = setOf("none", "low", "safe")
private val SEVERE_RISKS = setOf("high", "critical")

/** `web_search` → `Web search`. */
fun humanize(name: String): String =
  name.replace('_', ' ').replace('.', ' ').trim().replaceFirstChar { it.titlecase(Locale.getDefault()) }

fun formatDuration(seconds: Double): String = when {
  seconds < 1 -> "${(seconds * 1000).toInt()} ms"
  seconds < 60 -> String.format(Locale.getDefault(), "%.1f s", seconds)
  else -> "${(seconds / 60).toInt()} min ${(seconds % 60).toInt()} s"
}

/** True for a memory tool call that Hermes staged for review instead of writing. */
internal fun stagedMemoryWrite(item: TranscriptItem.Tool): Boolean {
  if (item.name != "memory" || item.status != ToolStatus.Succeeded) return false
  val out = item.output ?: return false
  return runCatching {
    (io.github.rashkash103.hermes.core.rpc.GatewayJson.parseToJsonElement(out) as? kotlinx.serialization.json.JsonObject)
      ?.get("staged")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content == "true" } == true
  }.getOrDefault(false)
}
