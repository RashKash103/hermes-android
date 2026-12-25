package io.github.rashkash103.hermes.ui.threads

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.data.PinnedArtifact
import io.github.rashkash103.hermes.ui.artifacts.ArtifactKind
import io.github.rashkash103.hermes.ui.artifacts.ArtifactPins
import io.github.rashkash103.hermes.ui.artifacts.ArtifactViewer
import io.github.rashkash103.hermes.ui.artifacts.Dashboard
import io.github.rashkash103.hermes.ui.artifacts.LocalArtifactPins
import io.github.rashkash103.hermes.ui.artifacts.StatGrid
import io.github.rashkash103.hermes.ui.artifacts.iconRes

/**
 * Pinned artifacts, a row of cards above the threads. A card opens the artifact full screen, at its
 * newest version, with a way to its thread; unpinning is in the viewer.
 */
@Composable
fun PinnedSection(
  pins: List<PinnedArtifact>,
  onRefresh: (key: String) -> Unit,
  onUnpin: (key: String) -> Unit,
  onOpenThread: (threadId: String) -> Unit,
  modifier: Modifier = Modifier,
) {
  var open by rememberSaveable { mutableStateOf<String?>(null) }
  Column(modifier.testTag("pinned"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(
      "Pinned",
      style = MaterialTheme.typography.titleSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(start = 4.dp).semantics { heading() },
    )
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(end = 16.dp)) {
      items(pins, key = { it.pin.key }) { p -> PinCard(p, onClick = { open = p.pin.key }, Modifier.animateItem()) }
    }
  }
  val shown = pins.firstOrNull { it.pin.key == open }
  if (open != null && shown == null) open = null
  shown?.let { p ->
    LaunchedEffect(p.pin.key) { onRefresh(p.pin.key) }
    val artifact = p.artifact
    if (artifact == null) {
      // Pinned on another phone and not read here yet: the refresh above fetches it.
      androidx.compose.ui.window.Dialog(onDismissRequest = { open = null }) { LoadingIndicator() }
    } else {
      val pins = remember(pins) { ArtifactPins(pins.map { it.pin.ref }.toSet()) { onUnpin(p.pin.key); open = null } }
      CompositionLocalProvider(LocalArtifactPins provides pins) {
        // Pinned from the Library, it goes to the thread Hermes last showed it in, if there's one.
        val threadId = p.pin.thread.ifBlank { artifact.thread.orEmpty() }
        val toThread = if (threadId.isBlank()) null else ({ open = null; onOpenThread(threadId) })
        androidx.compose.runtime.CompositionLocalProvider(
          io.github.rashkash103.hermes.ui.artifacts.LocalArtifactThread provides toThread?.let { io.github.rashkash103.hermes.ui.artifacts.ArtifactThread(threadId, it) },
        ) {
          ArtifactViewer(artifact, onDismiss = { open = null }, onOpenThread = toThread)
        }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PinCard(p: PinnedArtifact, onClick: () -> Unit, modifier: Modifier = Modifier) {
  val colors = MaterialTheme.colorScheme
  val a = p.artifact
  val kind = a?.kind ?: runCatching { ArtifactKind.valueOf(p.pin.kind) }.getOrDefault(ArtifactKind.Markdown)
  Card(
    onClick = onClick,
    colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer),
    shape = MaterialTheme.shapes.large,
    modifier = modifier.width(248.dp).heightIn(min = 72.dp).testTag("pin-card"),
  ) {
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(36.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(colors.tertiaryContainer), contentAlignment = Alignment.Center) {
          Icon(painterResource(kind.iconRes()), null, Modifier.size(18.dp), tint = colors.onTertiaryContainer)
        }
        Column(Modifier.weight(1f)) {
          Text(a?.title ?: kind.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
          Text(a?.subtitle ?: "Tap to load", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
      }
      if (a?.kind == ArtifactKind.Dashboard) {
        val dashboard = remember(a.source) { Dashboard.parse(a.source) }
        val today = remember { java.time.LocalDate.now() }
        val lines = remember(dashboard, today) { dashboard?.let { io.github.rashkash103.hermes.ui.artifacts.PinPreview.lines(it, today) }.orEmpty() }
        if (lines.isNotEmpty()) {
          Column(Modifier.fillMaxWidth().testTag("pin-preview"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            lines.forEach { item ->
              Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(item.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                item.meta?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = colors.primary, maxLines = 1) }
              }
            }
          }
        } else {
          val stats = dashboard?.sections?.firstNotNullOfOrNull { it as? Dashboard.Stats }?.items?.take(2)
          stats?.let { Box(Modifier.fillMaxWidth()) { StatGrid(it, columns = 2, compact = true) } }
        }
      }
    }
  }
}
