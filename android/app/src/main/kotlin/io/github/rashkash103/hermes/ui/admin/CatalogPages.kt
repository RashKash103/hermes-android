package io.github.rashkash103.hermes.ui.admin

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.model.ImageData
import com.mikepenz.markdown.model.ImageTransformer
import com.mikepenz.markdown.model.rememberMarkdownState
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.ArtifactImages
import io.github.rashkash103.hermes.data.CatalogPlugin
import io.github.rashkash103.hermes.data.CatalogReadme
import io.github.rashkash103.hermes.data.InstallRequest
import io.github.rashkash103.hermes.ui.artifacts.LocalArtifactImages

/** Pixels on the long side a catalog picture is decoded to: sharp across a phone or an unfolded screen. */
private const val PICTURE_SIDE = 1440

/**
 * A catalog plugin's page, as Hermes' Marketplace shows it: its banner, what it is, installing it,
 * its screenshots and its README at the pinned commit. Pictures and the README are fetched by the
 * hermes-android plugin, never by the phone (see [ArtifactImages]).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CatalogPluginPage(
  e: CatalogPlugin,
  installed: Boolean,
  canInstall: Boolean,
  proposes: Boolean,
  keys: Boolean,
  working: Boolean,
  failure: String?,
  readme: Loadable<CatalogReadme>?,
  onBack: () -> Unit,
  onLoadReadme: () -> Unit = {},
  onInstall: (InstallRequest) -> Unit,
) {
  val uri = LocalUriHandler.current
  // Not saved across recreation: a key shouldn't sit in saved state.
  val values = remember(e.name) { mutableStateMapOf<String, String>() }
  val settable = if (keys) e.settableEnv else emptyList()
  val request = e.installRequest()?.withKeys(values.toMap())
  LaunchedEffect(e.name) { if (e.readme) onLoadReadme() }
  val meta = listOf(e.tier.replaceFirstChar { it.uppercase() }, e.maintainer, e.version.ifBlank { e.sha.take(7) }, e.category)
    .filter { it.isNotBlank() }.joinToString(" · ")
  AdminScaffold(e.displayName, meta, "catalog-page", onBack, false, onLoadReadme) {
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
      if (e.image.isNotBlank()) {
        item(key = "banner") { Picture(e.image, e.displayName, Modifier.fillMaxWidth().aspectRatio(2f), crop = true) }
      }
      item(key = "description") { Description(e.description) }
      item(key = "install") {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())) {
          when {
            installed -> StatusText("Hermes has it already.", true)
            !canInstall -> Note("Update the bridge to install from here.")
            request == null -> Note("This entry can't be installed from here.")
            else -> {
              settable.forEach { name -> KeyField(name, values[name].orEmpty(), { values[name] = it }, working, optional = false, set = false) }
              // Stays lit while working (it says so), rather than greying out as if refused.
              val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
              Button(onClick = { keyboard?.hide(); if (!working) onInstall(request) }, modifier = Modifier.fillMaxWidth().height(56.dp).testTag("catalog-install")) {
                if (working) {
                  LoadingIndicator(Modifier.size(24.dp), color = MaterialTheme.colorScheme.onPrimary)
                  Spacer(Modifier.width(12.dp))
                  Text(if (proposes) "Proposing…" else "Installing…")
                } else {
                  Text(if (proposes) "Propose" else "Install")
                }
              }
              failure?.let {
                io.github.rashkash103.hermes.ui.components.ErrorNote(it, tag = "catalog-install-error")
              }
              Note(
                (if (e.reviewed) "" else "Community plugins come from their authors: install only ones you trust. ") +
                  "It's pinned to the commit the catalog lists, and ${if (proposes) "proposing" else "installing"} asks for biometrics.",
              )
            }
          }
        }
      }
      val elsewhere = e.requiresEnv - settable.toSet()
      if (elsewhere.isNotEmpty()) {
        item(key = "elsewhere") {
          Text(
            "It reads ${elsewhere.joinToString(", ")} from Hermes' environment. Set ${if (elsewhere.size == 1) "it" else "them"} on Hermes' side.",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("catalog-env-elsewhere"),
          )
        }
      }
      if (e.knownIssues.isNotEmpty()) {
        item(key = "issues") {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            e.knownIssues.forEach { issue ->
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(painterResource(R.drawable.ic_warning), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                Text(issue, style = MaterialTheme.typography.bodySmall)
              }
            }
          }
        }
      }
      if (e.screenshots.isNotEmpty()) {
        item(key = "screenshots") {
          LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.testTag("catalog-screenshots")) {
            items(e.screenshots) { url -> Picture(url, null, Modifier.height(280.dp), crop = false) }
          }
        }
      }
      if (e.docsUrl.isNotBlank()) {
        item(key = "docs") {
          TextButton(onClick = { runCatching { uri.openUri(e.docsUrl) } }, modifier = Modifier.testTag("catalog-docs")) {
            Icon(painterResource(R.drawable.ic_open_in_new), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Read its docs")
          }
        }
      }
      if (e.readme && readme != null) {
        item(key = "readme") { Readme(readme, onLoadReadme) }
      }
    }
  }
}

/** The catalog's description, a few lines until it's opened: some are a page long. */
@Composable
private fun Description(text: String) {
  var open by remember(text) { mutableStateOf(false) }
  var overflows by remember(text) { mutableStateOf(false) }
  Column(Modifier.animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())) {
    Text(
      text,
      style = MaterialTheme.typography.bodyLarge,
      maxLines = if (open) Int.MAX_VALUE else 4,
      overflow = TextOverflow.Ellipsis,
      onTextLayout = { if (it.hasVisualOverflow) overflows = true },
      modifier = Modifier.testTag("catalog-description"),
    )
    if (overflows) {
      TextButton(onClick = { open = !open }, contentPadding = PaddingValues(0.dp), modifier = Modifier.testTag("catalog-description-more")) {
        Text(if (open) "Less" else "More")
      }
    }
  }
}

@Composable
private fun Readme(state: Loadable<CatalogReadme>, onRetry: () -> Unit) {
  val uri = LocalUriHandler.current
  val images = LocalArtifactImages.current
  Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("catalog-readme")) {
    Text("README", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    when (state) {
      Loadable.Loading -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { LoadingIndicator() }
      is Loadable.Failed -> Row(verticalAlignment = Alignment.CenterVertically) {
        Text(state.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        TextButton(onClick = onRetry) { Text("Try again") }
      }
      is Loadable.Ready -> {
        val transformer = remember(images) { HermesImageTransformer(images) }
        val type = MaterialTheme.typography
        Markdown(
          rememberMarkdownState(state.value.markdown, immediate = true),
          typography = com.mikepenz.markdown.m3.markdownTypography(
            h1 = type.headlineSmall, h2 = type.titleLarge, h3 = type.titleMedium, h4 = type.titleSmall, h5 = type.titleSmall, h6 = type.titleSmall,
          ),
          imageTransformer = transformer,
          modifier = Modifier.fillMaxWidth(),
        )
        if (state.value.url.isNotBlank()) {
          TextButton(onClick = { runCatching { uri.openUri(state.value.url) } }) {
            Icon(painterResource(R.drawable.ic_open_in_new), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (state.value.truncated) "It's long: read the rest where it's kept" else "Open where it's kept")
          }
        }
      }
    }
  }
}

/** README pictures, fetched by the hermes-android plugin like every other picture the phone shows. */
private class HermesImageTransformer(private val images: ArtifactImages?) : ImageTransformer {
  @Composable
  override fun transform(link: String): ImageData? {
    val loader = images ?: return null
    val bitmap by produceState<ImageBitmap?>(null, link) { value = loader.load(link, PICTURE_SIDE)?.asImageBitmap() }
    return bitmap?.let { ImageData(BitmapPainter(it), modifier = Modifier.fillMaxWidth(), contentDescription = null) }
  }
}

/** A catalog picture: a quiet placeholder until the plugin has fetched it, nothing if it can't. */
@Composable
private fun Picture(url: String, description: String?, modifier: Modifier, crop: Boolean) {
  val images = LocalArtifactImages.current
  var failed by remember(url) { mutableStateOf(false) }
  val bitmap by produceState<ImageBitmap?>(null, url, images) {
    value = images?.load(url, PICTURE_SIDE)?.asImageBitmap()
    if (value == null) failed = true
  }
  if (failed) return
  val shape = MaterialTheme.shapes.large
  val b = bitmap
  if (b == null) {
    val ratio = if (crop) 2f else 9f / 16f
    Box(modifier.aspectRatio(ratio, matchHeightConstraintsFirst = !crop).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh))
  } else {
    Image(
      b, description,
      contentScale = if (crop) ContentScale.Crop else ContentScale.Fit,
      modifier = (if (crop) modifier else modifier.aspectRatio(b.width.toFloat() / b.height, matchHeightConstraintsFirst = true)).clip(shape),
    )
  }
}

@Composable
private fun Note(text: String) {
  Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** How installing a catalog plugin went: proposed for review (with the proposal), or installed. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CatalogDonePage(e: CatalogPlugin, done: CatalogInstall.Done, onBack: () -> Unit) {
  val uri = LocalUriHandler.current
  AdminScaffold(e.displayName, null, "catalog-done", onBack, false, {}) {
    Column(
      Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Surface(shape = MaterialShapes.Cookie9Sided.toShape(), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(112.dp)) {
        Box(contentAlignment = Alignment.Center) {
          Icon(painterResource(R.drawable.ic_check), null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
      }
      Text(
        if (done.proposed) "Proposed" else "Installed",
        style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center,
        modifier = Modifier.testTag("catalog-done-title"),
      )
      Text(
        done.message.ifBlank { if (done.proposed) "${e.displayName} is proposed for review." else "Hermes has ${e.displayName} now." },
        style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
      )
      if (done.proposed && done.message.isBlank()) {
        Text(
          "It reaches Hermes once the change is accepted and Hermes restarts.",
          style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
      }
      Spacer(Modifier.height(8.dp))
      done.url?.let { url ->
        Button(onClick = { runCatching { uri.openUri(url) } }, modifier = Modifier.fillMaxWidth().testTag("catalog-done-open")) {
          Icon(painterResource(R.drawable.ic_open_in_new), null, Modifier.size(18.dp))
          Spacer(Modifier.width(8.dp))
          Text(if (done.proposed) "Review the proposal" else "Open")
        }
      }
      // One main button: the proposal to review when there is one, else the way back.
      if (done.url != null) {
        OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth().testTag("catalog-done-back")) { Text("Back to the catalog") }
      } else {
        Button(onClick = onBack, modifier = Modifier.fillMaxWidth().testTag("catalog-done-back")) { Text("Back to the catalog") }
      }
    }
  }
}
