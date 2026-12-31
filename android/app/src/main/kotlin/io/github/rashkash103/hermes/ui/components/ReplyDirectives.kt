package io.github.rashkash103.hermes.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.ArtifactImages
import io.github.rashkash103.hermes.data.PreviewFile
import io.github.rashkash103.hermes.data.TranscriptItem
import io.github.rashkash103.hermes.ui.artifacts.Artifact
import io.github.rashkash103.hermes.ui.artifacts.ArtifactCard
import io.github.rashkash103.hermes.ui.artifacts.ArtifactKind
import io.github.rashkash103.hermes.ui.artifacts.InlinePage
import io.github.rashkash103.hermes.ui.artifacts.LocalLiveArtifacts
import io.github.rashkash103.hermes.ui.artifacts.TranscriptDirective
import io.github.rashkash103.hermes.ui.theme.CodeStyle

/**
 * What a directive in a reply can do here: send a message as the user (null where the thread
 * can't), whether its reply is still streaming, and [epoch], which moves when a turn ends, so a
 * page the agent rewrote is read again.
 */
data class DirectiveContext(
  val onSend: ((String) -> Unit)? = null,
  val streaming: Boolean = false,
  val epoch: Int = 0,
  /** The message's pictures, so one opened swipes to the others. */
  val gallery: MessageGallery? = null,
)

/** The pictures one reply shows, in the order they're drawn: the image viewer pages through them. */
class MessageGallery {
  private val pictures = androidx.compose.runtime.mutableStateListOf<Pair<String, androidx.compose.ui.graphics.ImageBitmap>>()
  val size: Int get() = pictures.size

  /** Adds [key]'s picture (once) and returns its page. */
  fun add(key: String, bitmap: androidx.compose.ui.graphics.ImageBitmap): Int {
    val at = pictures.indexOfFirst { it.first == key }
    if (at >= 0) {
      if (pictures[at].second !== bitmap) pictures[at] = key to bitmap
      return at
    }
    pictures += key to bitmap
    return pictures.size - 1
  }

  fun name(i: Int): String = pictures.getOrNull(i)?.first?.substringAfterLast('/').orEmpty()

  fun bitmap(i: Int) = pictures.getOrNull(i)?.second
}

/**
 * Hermes' transcript directives, drawn natively: core's ::preview, and the catalog plugins'
 * ::followups, ::echarts, ::workflow and ::cloud-file (their Desktop JS can't run here; the
 * formats come from their sources at the catalog's pins). ::avatar is a desktop overlay: nothing.
 */
@Composable
fun ReplyDirective(d: TranscriptDirective, ctx: DirectiveContext, modifier: Modifier = Modifier) {
  when (d.name) {
    "preview" -> PreviewDirective(d, ctx, modifier)
    "followups" -> FollowupChips(d, ctx, modifier)
    "echarts" -> EChart(d, ctx, modifier)
    "workflow" -> WorkflowCard(d, ctx, modifier)
    "cloud-file" -> CloudFileCard(d, ctx, modifier)
    "avatar" -> Unit
    else -> Text(d.source, modifier)
  }
}

// ---------- ::preview ----------

private val HTML = Regex("\\.html?$", RegexOption.IGNORE_CASE)
private val PICTURE = Regex("\\.(png|jpe?g|gif|webp)$", RegexOption.IGNORE_CASE)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PreviewDirective(d: TranscriptDirective, ctx: DirectiveContext, modifier: Modifier) {
  val target = (d.attrs["file"] ?: d.attrs["path"] ?: d.attrs["url"]).orEmpty().trim().trim('`')
  if (target.isEmpty()) return
  if (target.startsWith("https://") || target.startsWith("http://")) {
    PreviewCard(TranscriptItem.Preview(d.source, target, d.attrs["label"] ?: target.substringAfterLast('/').ifBlank { target }), modifier)
    return
  }
  val name = target.substringAfterLast('/')
  if (!HTML.containsMatchIn(target) && !PICTURE.containsMatchIn(target)) {
    PreviewCard(TranscriptItem.Preview(d.source, target, name, open = false), modifier)
    return
  }
  // Mid-reply the file is often still being written: wait for the turn to settle, as Desktop does.
  if (ctx.streaming) {
    Row(modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
      LoadingIndicator(Modifier.size(24.dp))
      Text("  Drawing $name…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    return
  }
  HostFile(target, name, d.attrs["height"]?.toIntOrNull() ?: 280, ctx, modifier.testTag("directive-preview"))
}

/** A page or picture on the Hermes host, read by the plugin: drawn inline, or why it can't be. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun HostFile(path: String, name: String, initialHeight: Int, ctx: DirectiveContext, modifier: Modifier) {
  val live = LocalLiveArtifacts.current
  val file by produceState(live?.peekPreview(path), path, ctx.epoch, live) {
    value = live?.previewFile(path) ?: PreviewFile.Failed("Update the app's plugin in Hermes to see this here.")
  }
  when (val f = file) {
    null -> Box(modifier.fillMaxWidth().heightIn(min = 120.dp), contentAlignment = Alignment.Center) { LoadingIndicator() }
    is PreviewFile.Page -> InlinePage(f.html, f.name, ctx.onSend, modifier, initialHeight)
    is PreviewFile.Picture -> {
      val bitmap = remember(f) { ArtifactImages.decode(f.bytes, 2048)?.asImageBitmap() }
      if (bitmap != null) {
        val gallery = ctx.gallery ?: remember { MessageGallery() }
        val page = remember(gallery, path, bitmap) { gallery.add(path, bitmap) }
        var open by rememberSaveable(path) { mutableStateOf(false) }
        Image(
          bitmap, f.name, contentScale = ContentScale.Fit,
          modifier = modifier.fillMaxWidth().heightIn(max = 480.dp).clip(MaterialTheme.shapes.large)
            .clickable(onClickLabel = "Open the picture") { open = true },
        )
        if (open) {
          ImageViewer(
            count = gallery.size,
            start = page,
            describe = { i -> gallery.name(i).ifBlank { "Picture" } },
            load = { i -> gallery.bitmap(i) },
            onDismiss = { open = false },
          )
        }
      } else {
        PreviewCard(TranscriptItem.Preview(path, path, name, open = false), modifier)
      }
    }
    is PreviewFile.Failed -> Surface(
      color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large, modifier = modifier.fillMaxWidth(),
    ) {
      Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(painterResource(R.drawable.ic_web), null, Modifier.size(20.dp))
        Column(Modifier.weight(1f)) {
          Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
          Text(f.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
    }
  }
}

// ---------- ::followups ----------

/** One follow-up: what it sends, a dim line under it, and a badge (label="1:kind:text"). */
internal data class Followup(val text: String, val subtitle: String?, val badge: String?, val tone: Tone)

internal enum class Tone { Accent, Warning, Destructive }

/** The chips of a ::followups directive (followup-chips plugin, desktop/plugin.js 165-212, 590-594, 755-776). */
internal fun followups(attrs: Map<String, String>): List<Followup> {
  val numbered = attrs.keys.mapNotNull { k -> Regex("^q(\\d+)$").matchEntire(k)?.groupValues?.get(1)?.toIntOrNull()?.let { it to k } }
    .sortedBy { it.first }
    .mapNotNull { (n, k) -> attrs[k]?.trim()?.takeIf { it.isNotEmpty() }?.let { n to it } }
  val badges = HashMap<Int, Pair<String, String>>()
  attrs["label"]?.split(';')?.forEach { entry ->
    val parts = entry.trim().split(':')
    val i = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: return@forEach
    val kind = parts.getOrNull(1)?.trim().orEmpty()
    if (kind.isNotEmpty() && i !in badges) badges[i] = kind to (parts.getOrNull(2)?.trim().orEmpty().ifEmpty { kind.replaceFirstChar { it.uppercase() } })
  }
  val risky = attrs["risky"]?.split(Regex("[\\s,]+"))?.mapNotNull { it.toIntOrNull() }?.toSet().orEmpty()
  return numbered.mapIndexed { index, (n, text) ->
    val position = index + 1
    val badge = badges[position]
    val tone = when (badge?.first?.lowercase()) {
      "risk", "destructive", "destructief", "gevaar", "danger" -> Tone.Destructive
      "duur", "traag", "slow", "expensive" -> Tone.Warning
      else -> if (badge == null && position in risky) Tone.Destructive else Tone.Accent
    }
    Followup(text, attrs["d$n"]?.trim()?.takeIf { it.isNotEmpty() }, badge?.second ?: if (position in risky) "Risky" else null, tone)
  }
}

@Composable
private fun FollowupChips(d: TranscriptDirective, ctx: DirectiveContext, modifier: Modifier) {
  val items = remember(d.attrs) { followups(d.attrs) }
  if (items.isEmpty()) return
  val kind = d.attrs["kind"]?.lowercase()
  val multi = kind == "multi" || kind == "answer"
  var chosen by rememberSaveable(d.source) { mutableStateOf<String?>(null) }
  val checked = remember(d.source) { mutableStateListOf<Int>() }
  val answers = remember(d.source) { mutableStateListOf(*Array(items.size) { "" }) }
  val send = ctx.onSend
  val enabled = send != null && chosen == null && !ctx.streaming
  val colors = MaterialTheme.colorScheme
  Column(modifier.fillMaxWidth().padding(vertical = 4.dp).animateContentSize().testTag("directive-followups"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    d.attrs["title"]?.takeIf { it.isNotBlank() }?.let {
      Text(it, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
    }
    items.forEachIndexed { i, f ->
      val picked = chosen == f.text
      Surface(
        color = if (picked) colors.secondaryContainer else colors.surfaceContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().alpha(if (chosen != null && !picked) 0.72f else 1f)
          .clip(MaterialTheme.shapes.large)
          .clickable(enabled = enabled) {
            if (multi) {
              if (i in checked) checked.remove(i) else checked.add(i)
            } else {
              chosen = f.text
              send?.invoke(f.text)
            }
          }
          .testTag("followup-${i + 1}"),
      ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
          if (multi) Checkbox(checked = i in checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.padding(end = 10.dp))
          Column(Modifier.weight(1f)) {
            Text(f.text, style = MaterialTheme.typography.bodyMedium)
            f.subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
            if (kind == "answer" && i in checked && chosen == null) {
              OutlinedTextField(
                answers[i], { answers[i] = it }, singleLine = true, enabled = enabled,
                placeholder = { Text("Your answer") }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
              )
            }
          }
          f.badge?.let { b ->
            val (bg, fg) = when (f.tone) {
              Tone.Destructive -> colors.errorContainer to colors.onErrorContainer
              Tone.Warning -> colors.tertiaryContainer to colors.onTertiaryContainer
              Tone.Accent -> colors.primaryContainer to colors.onPrimaryContainer
            }
            Surface(color = bg, contentColor = fg, shape = MaterialTheme.shapes.small, modifier = Modifier.padding(start = 8.dp)) {
              Text(b, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
            }
          }
          if (picked) Icon(painterResource(R.drawable.ic_check), "Sent", Modifier.padding(start = 8.dp).size(18.dp))
        }
      }
    }
    if (multi && chosen == null) {
      Button(
        onClick = {
          val text = checked.sorted().joinToString("\n") { i ->
            val a = answers[i].trim()
            "${i + 1}. ${items[i].text}" + if (kind == "answer" && a.isNotEmpty()) ": $a" else ""
          }
          chosen = text
          send?.invoke(text)
        },
        enabled = enabled && checked.isNotEmpty(),
        modifier = Modifier.testTag("followups-send"),
      ) { Text("Send") }
    }
    val other = d.attrs["other"] ?: d.attrs["free"]
    if (!multi && (other == "true" || other == "1") && chosen == null) {
      var text by rememberSaveable(d.source) { mutableStateOf("") }
      val submit = {
        if (text.isNotBlank()) {
          chosen = text.trim()
          send?.invoke(text.trim())
        }
      }
      OutlinedTextField(
        text, { text = it }, singleLine = true, enabled = enabled,
        placeholder = { Text(d.attrs["otherlabel"]?.takeIf { it.isNotBlank() } ?: "Something else…") },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { submit() }),
        trailingIcon = { IconButton(onClick = submit, enabled = enabled && text.isNotBlank()) { Icon(painterResource(R.drawable.ic_arrow_upward), "Send") } },
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().testTag("followups-other"),
      )
    }
  }
}

// ---------- ::echarts ----------

@Composable
private fun EChart(d: TranscriptDirective, ctx: DirectiveContext, modifier: Modifier) {
  if (ctx.streaming) {
    Text("Reading chart data…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
    return
  }
  val spec = remember(d.attrs) { EChartsSpec.toVegaLite(d.attrs) }
  spec.fold(
    onSuccess = { ArtifactCard(Artifact(ArtifactKind.VegaLite, it, d.attrs["title"]?.takeIf { t -> t.isNotBlank() } ?: "Chart"), modifier) },
    onFailure = { e ->
      Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
          Text("Couldn't draw this chart: ${e.message}", style = MaterialTheme.typography.bodySmall)
          Text(d.source, style = MaterialTheme.typography.bodySmall.merge(CodeStyle), maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
      }
    },
  )
}

// ---------- ::workflow ----------

/** A hermes-workflows run. Its live state is the plugin's dashboard API, which the phone can't reach: ask Hermes instead. */
@Composable
private fun WorkflowCard(d: TranscriptDirective, ctx: DirectiveContext, modifier: Modifier) {
  val id = d.attrs["id"]?.trim().orEmpty()
  if (!Regex("^[\\w.-]+$").matches(id)) {
    Text("workflow", modifier)
    return
  }
  SummaryCard(
    R.drawable.ic_account_tree, "Workflow run", id, "Its live view is on the Workflows page in Hermes Desktop.",
    action = ctx.onSend?.let { send -> "Ask how it's going" to { send("How is workflow run $id going?") } },
    modifier = modifier.testTag("directive-workflow"),
  )
}

// ---------- ::cloud-file ----------

/** A file on the Hermes host (hermes-cloud-file-manager). Pages and pictures in Hermes' working folder open here. */
@Composable
private fun CloudFileCard(d: TranscriptDirective, ctx: DirectiveContext, modifier: Modifier) {
  val path = d.attrs["path"].orEmpty()
  val valid = path.length in 1..4096 && path.none { it == '\r' || it == '\n' || it == '\u0000' } &&
    (path.startsWith("/") || Regex("^[A-Za-z]:[\\\\/]").containsMatchIn(path))
  if (!valid) {
    Text(d.source, style = MaterialTheme.typography.bodySmall.merge(CodeStyle), modifier = modifier)
    return
  }
  val name = path.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')
  val folder = path.removeSuffix(name).trimEnd('/', '\\').ifEmpty { "/" }
  var open by rememberSaveable(path) { mutableStateOf(false) }
  val showable = HTML.containsMatchIn(name) || PICTURE.containsMatchIn(name)
  Column(modifier.fillMaxWidth().testTag("directive-cloud-file"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    SummaryCard(
      R.drawable.ic_description, name, folder, null,
      action = if (showable) (if (open) "Hide" else "Show") to { open = !open } else null,
    )
    if (open) HostFile(path, name, 280, ctx, Modifier)
  }
}

@Composable
private fun SummaryCard(icon: Int, title: String, subtitle: String, note: String?, action: Pair<String, () -> Unit>?, modifier: Modifier = Modifier) {
  Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large, modifier = modifier.fillMaxWidth()) {
    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
      Icon(painterResource(icon), null, Modifier.size(20.dp))
      Spacer(Modifier.width(12.dp))
      Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(subtitle, style = MaterialTheme.typography.bodySmall.merge(CodeStyle), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
      }
      action?.let { (label, run) -> TextButton(onClick = run) { Text(label) } }
    }
  }
}
