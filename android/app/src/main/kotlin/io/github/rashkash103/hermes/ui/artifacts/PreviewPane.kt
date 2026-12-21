package io.github.rashkash103.hermes.ui.artifacts

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.AllowedSites
import io.github.rashkash103.hermes.data.ArtifactImages
import io.github.rashkash103.hermes.data.PageSites
import io.github.rashkash103.hermes.data.PreviewFile
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * Hermes Desktop's preview pane, on a phone: a page or picture from Hermes' working folder, full
 * screen. A page starts offline; when it asks for a site, the user can allow that site for it.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PreviewPane(path: String, label: String, onDismiss: () -> Unit) {
  val live = LocalLiveArtifacts.current
  var reads by remember { mutableIntStateOf(0) }
  val file by produceState<PreviewFile?>(null, path, reads) {
    value = null
    value = live?.previewFile(path) ?: PreviewFile.Failed("Update the app's plugin in Hermes to see this here.")
  }
  Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    val view = LocalView.current
    val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    SideEffect {
      (view.parent as? DialogWindowProvider)?.window?.let { window ->
        WindowCompat.getInsetsController(window, view).apply {
          isAppearanceLightStatusBars = light
          isAppearanceLightNavigationBars = light
        }
      }
    }
    Scaffold(
      topBar = {
        TopAppBar(
          title = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
          navigationIcon = { IconButton(onClick = onDismiss) { Icon(painterResource(R.drawable.ic_close), "Close") } },
          actions = { IconButton(onClick = { reads++ }) { Icon(painterResource(R.drawable.ic_refresh), "Reload") } },
        )
      },
      modifier = Modifier.fillMaxSize().testTag("preview-pane"),
    ) { padding ->
      Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
        when (val f = file) {
          null -> LoadingIndicator()
          is PreviewFile.Page -> PreviewPage(f.html, label)
          is PreviewFile.Picture -> {
            val bitmap = remember(f) { ArtifactImages.decode(f.bytes, 2048)?.asImageBitmap() }
            if (bitmap != null) Image(bitmap, label, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) else Text("The app couldn't read this picture.")
          }
          is PreviewFile.Failed -> Text(f.message, Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
    }
  }
}

@Composable
private fun PreviewPage(html: String, title: String) {
  var allowed by remember(html) { mutableStateOf(AllowedSites.of(html)) }
  val sites = remember(html, allowed) { PageSites(allowed) }
  // Settled before it's shown, and fixed from then on: a name can't slip in under the user's finger.
  // The page asks again for anything it missed once it's drawn again.
  var asking by remember(sites) { mutableStateOf(emptySet<String>()) }
  LaunchedEffect(sites) {
    sites.wanted.first { it.isNotEmpty() }
    delay(1000)
    asking = sites.wanted.value
  }
  Column(Modifier.fillMaxSize()) {
    if (asking.isNotEmpty()) {
      SiteRequest(asking.sorted(), more = allowed.isNotEmpty(), onKeep = { asking = emptySet() }, onAllow = { allowed = AllowedSites.allow(html, asking) })
    }
    key(sites) { PageWebView(html, title, sites, Modifier.fillMaxWidth().weight(1f)) }
  }
}

/** Names every site the page wants, in full, for the user to allow or not. */
@Composable
internal fun SiteRequest(sites: List<String>, more: Boolean, onKeep: () -> Unit, onAllow: () -> Unit, modifier: Modifier = Modifier) {
  Surface(
    color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    shape = MaterialTheme.shapes.extraLarge, modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).testTag("site-request"),
  ) {
    Column(Modifier.padding(start = 16.dp, top = 16.dp, end = 12.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(painterResource(R.drawable.ic_cloud_off), null)
        Column {
          Text(if (more) "This page also wants to load from:" else "This page is offline. It wants to load from:", style = MaterialTheme.typography.bodyMedium)
          sites.forEach { Text(it, style = MaterialTheme.typography.titleSmall) }
        }
      }
      Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onKeep) { Text("Not now") }
        Button(onClick = onAllow, modifier = Modifier.testTag("site-allow")) { Text("Allow") }
      }
    }
  }
}
