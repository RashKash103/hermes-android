package io.github.rashkash103.hermes.ui.artifacts

import androidx.compose.material3.LoadingIndicator
import androidx.compose.ui.draw.alpha
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import io.github.rashkash103.hermes.R
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private fun ArtifactKind.icon(): Int = when (this) {
  ArtifactKind.Mermaid -> R.drawable.ic_account_tree
  ArtifactKind.VegaLite, ArtifactKind.Vega -> R.drawable.ic_bar_chart
  ArtifactKind.Svg -> R.drawable.ic_image
  ArtifactKind.Html, ArtifactKind.Widget -> R.drawable.ic_web
  ArtifactKind.Markdown -> R.drawable.ic_description
  ArtifactKind.Csv -> R.drawable.ic_table
  ArtifactKind.Dashboard -> R.drawable.ic_dashboard
}

/**
 * Pinning from the viewer: which artifacts are pinned (by [io.github.rashkash103.hermes.data.PinRepository.refOf]
 * of their pin id) and how to pin or unpin one. Not provided where pinning makes no sense (previews).
 */
data class ArtifactPins(val pinned: Set<String>, val toggle: (Artifact) -> Unit) {
  fun isPinned(a: Artifact) = io.github.rashkash103.hermes.data.PinRepository.refOf(a.pinId) in pinned
}

val LocalArtifactPins = androidx.compose.runtime.compositionLocalOf<ArtifactPins?> { null }

/** Where an open viewer finds a newer version of a show_artifact artifact; null in previews. */
val LocalLiveArtifacts = androidx.compose.runtime.staticCompositionLocalOf<io.github.rashkash103.hermes.data.LiveArtifacts?> { null }

internal fun ArtifactKind.iconRes(): Int = icon()

/** A block of a reply the app can show rendered: its kind and title, Open, and its code on demand. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ArtifactCard(given: Artifact, modifier: Modifier = Modifier) {
  val artifact = rememberLiveArtifact(given)
  var open by rememberSaveable { mutableStateOf(false) }
  var showCode by rememberSaveable { mutableStateOf(false) }
  val colors = MaterialTheme.colorScheme
  Card(
    onClick = { open = true },
    colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer),
    shape = MaterialTheme.shapes.large,
    modifier = modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("artifact-card"),
  ) {
    Column(Modifier.padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 4.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
          Modifier.size(40.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(colors.primaryContainer),
          contentAlignment = Alignment.Center,
        ) {
          Icon(painterResource(artifact.kind.icon()), null, Modifier.size(20.dp), tint = colors.onPrimaryContainer)
        }
        Column(Modifier.weight(1f)) {
          Text(artifact.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
          Text(
            artifact.subtitle,
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        IconButton(onClick = { showCode = !showCode }, modifier = Modifier.testTag("artifact-code")) {
          Icon(painterResource(R.drawable.ic_code), if (showCode) "Hide code" else "Show code", tint = colors.onSurfaceVariant)
        }
      }
      // A dashboard's headline numbers, right in the reply.
      if (artifact.kind == ArtifactKind.Dashboard) {
        val stats = remember(artifact.source) { Dashboard.parse(artifact.source)?.sections?.firstNotNullOfOrNull { it as? Dashboard.Stats }?.items?.take(3) }
        if (stats != null) Box(Modifier.padding(top = 12.dp, end = 8.dp)) { StatGrid(stats, columns = stats.size, compact = true) }
      }
      AnimatedVisibility(showCode) { CodeBlock(artifact.source, Modifier.padding(top = 8.dp, end = 8.dp)) }
    }
  }
  if (open) ArtifactViewer(artifact, onDismiss = { open = false })
}

@Composable
private fun CodeBlock(source: String, modifier: Modifier = Modifier) {
  Text(
    source,
    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
    modifier = modifier
      .fillMaxWidth()
      .clip(MaterialTheme.shapes.medium)
      .background(MaterialTheme.colorScheme.surfaceContainerHighest)
      .horizontalScroll(rememberScrollState())
      .padding(12.dp),
  )
}

/** The artifact full screen, rendered; or its code. Share sends the code as text. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtifactViewer(given: Artifact, onDismiss: () -> Unit, onOpenThread: (() -> Unit)? = null) {
  val pins = LocalArtifactPins.current
  // A tool artifact stays live while open: a revision from any thread or scheduled job replaces it.
  // A live dashboard also redraws itself, by its own script, on opening and while it stays open.
  // Bumped when a form's message is done, to fetch the revision it asked for at once.
  var refresh by remember { androidx.compose.runtime.mutableIntStateOf(0) }
  val feed = rememberLiveFeed(given, refresh)
  val artifact = feed?.shown ?: given
  var showCode by rememberSaveable { mutableStateOf(false) }
  val context = LocalContext.current
  // Its thread: the one it's open from; else the one Hermes last showed it in; else the one its
  // forms started on this phone. Its forms send there, and the top bar opens it.
  val openFrom = LocalArtifactThread.current
  val forms = LocalDashboardForms.current
  val opener = LocalThreadOpener.current
  val started by remember(forms, artifact.id) {
    artifact.id?.let { id -> forms?.threadOf(id) } ?: kotlinx.coroutines.flow.flowOf(null)
  }.collectAsState(null)
  val threadId = openFrom?.id ?: (feed?.kept ?: artifact).thread ?: started
  val thread = openFrom ?: threadId?.let { id -> ArtifactThread(id, opener?.let { open -> { onDismiss(); open(id) } }) }
  val toThread = onOpenThread ?: thread?.open
  androidx.compose.runtime.CompositionLocalProvider(LocalArtifactThread provides thread) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
      // Edge to edge, so the bars take the viewer's colours: dark icons on a light theme.
      val view = androidx.compose.ui.platform.LocalView.current
      val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
      androidx.compose.runtime.SideEffect {
        (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.let { window ->
          androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
          }
        }
      }
      Scaffold(
        topBar = {
          TopAppBar(
            title = { Text(artifact.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = {
              IconButton(onClick = onDismiss) { Icon(painterResource(R.drawable.ic_close), "Close") }
            },
            actions = {
              if (feed?.kept?.live != null) RefreshAction(feed)
              toThread?.let {
                IconButton(onClick = it, modifier = Modifier.testTag("viewer-thread")) { Icon(painterResource(R.drawable.ic_forum), "Open its thread") }
              }
              pins?.let { p ->
                val pinned = p.isPinned(artifact)
                // The kept copy, never a filtered view of it.
                IconButton(onClick = { p.toggle(feed?.kept ?: artifact) }, modifier = Modifier.testTag("viewer-pin")) {
                  Icon(painterResource(if (pinned) R.drawable.ic_keep_off else R.drawable.ic_keep), if (pinned) "Unpin" else "Pin to Threads")
                }
              }
              IconButton(onClick = { showCode = !showCode }, modifier = Modifier.testTag("viewer-code")) {
                Icon(painterResource(R.drawable.ic_code), if (showCode) "Show rendered" else "Show code")
              }
              IconButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                  .putExtra(Intent.EXTRA_SUBJECT, artifact.title)
                  .putExtra(Intent.EXTRA_TEXT, artifact.source)
                context.startActivity(Intent.createChooser(send, artifact.title))
              }) { Icon(painterResource(R.drawable.ic_share), "Share") }
            },
          )
        },
        modifier = Modifier.fillMaxSize(),
      ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
          if (showCode) {
            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) { CodeBlock(artifact.source) }
          } else if (artifact.source.isEmpty()) {
            // A kept artifact, still being read from the plugin.
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { androidx.compose.material3.LoadingIndicator() }
          } else if (artifact.kind == ArtifactKind.Markdown) {
            // A document renders natively, like a reply: selectable, themed, no WebView.
            androidx.compose.foundation.text.selection.SelectionContainer {
              Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp)) {
                com.mikepenz.markdown.m3.Markdown(
                  com.mikepenz.markdown.model.rememberMarkdownState(artifact.source, immediate = true),
                  modifier = Modifier.fillMaxWidth().testTag("artifact-document"),
                )
              }
            }
          } else if (artifact.kind == ArtifactKind.Dashboard) {
            val dashboard = remember(artifact.source) { Dashboard.parse(artifact.source) }
            if (dashboard != null) {
              DashboardView(dashboard, origin = FormOrigin(artifact.id, dashboard.title ?: artifact.title, refresh = { refresh++ }, thread = artifact.thread), header = feed?.takeIf { it.kept.live != null }?.let { f -> { LiveHeader(f) } })
            } else {
              Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) { CodeBlock(artifact.source) }
            }
          } else {
            ArtifactWebView(artifact, Modifier.fillMaxSize())
          }
        }
      }
    }
  }
}

private const val ASSETS_HOST = "appassets.androidplatform.net"
private const val ASSETS = "https://$ASSETS_HOST/assets/artifacts/"

private fun io.github.rashkash103.hermes.data.PageSites.answer(request: WebResourceRequest): WebResourceResponse? =
  fetch(request.method, request.url.toString(), request.requestHeaders.orEmpty())?.let { WebResourceResponse(it.mime, it.charset, it.code, it.reason, it.headers, it.body) }

/**
 * A `::preview` page inside a reply, as Hermes Desktop draws it: the app's theme under Desktop's
 * variable names, as tall as its content (120 to 1200 dp), and its clicks that ask to send a
 * prompt ([onSend]) sent as the user's own visible message. Null [onSend] drops them.
 */
@Composable
internal fun InlinePage(html: String, title: String, onSend: ((String) -> Unit)?, modifier: Modifier = Modifier, initialHeight: Int = 280) {
  var height by remember(html) { mutableStateOf(initialHeight.coerceIn(120, 1200)) }
  val send by androidx.compose.runtime.rememberUpdatedState(onSend)
  ArtifactWebView(
    Artifact(ArtifactKind.Widget, html, title),
    modifier.fillMaxWidth().height(height.dp),
    onWidget = { h, sends ->
      if (h > 0 && kotlin.math.abs(h - height) >= 4) height = h.coerceIn(48, 1200)
      sends.forEach { p -> send?.invoke(p) }
    },
  )
}

/** A page for the preview pane, styled by itself alone, whose requests [sites] answers. */
@Composable
internal fun PageWebView(html: String, title: String, sites: io.github.rashkash103.hermes.data.PageSites, modifier: Modifier = Modifier) =
  ArtifactWebView(Artifact(ArtifactKind.Html, html, title), modifier, sites = sites)

/**
 * A WebView that can show the artifact and nothing else: pages only from the app's own assets,
 * every other request refused, no file or content access, no JavaScript bridge, and navigation
 * only to a web link the user tapped, which opens in their browser.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ArtifactWebView(
  artifact: Artifact,
  modifier: Modifier = Modifier,
  /** For a widget: the content's height in CSS pixels (dp), and prompts it asked to send. */
  onWidget: ((height: Int, sends: List<String>) -> Unit)? = null,
  /** The preview pane's page: what it may load, by the app. Null: nothing. */
  sites: io.github.rashkash103.hermes.data.PageSites? = null,
) {
  var crashed by remember { mutableStateOf(false) }
  var ready by remember { mutableStateOf(false) }
  if (crashed) {
    Box(modifier.padding(24.dp), contentAlignment = Alignment.Center) {
      Text("Couldn't show this. Its code is still there.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    return
  }
  val onCrash = { crashed = true }
  val onReady = { ready = true }
  val colors = MaterialTheme.colorScheme
  val theme = remember(colors) {
    buildJsonObject {
      put("dark", colors.surface.luminance() < 0.5f)
      put(
        "colors",
        buildJsonObject {
          listOf(
            "primary" to colors.primary, "on-primary" to colors.onPrimary,
            "primary-container" to colors.primaryContainer, "on-primary-container" to colors.onPrimaryContainer,
            "secondary" to colors.secondary, "on-secondary" to colors.onSecondary,
            "secondary-container" to colors.secondaryContainer, "on-secondary-container" to colors.onSecondaryContainer,
            "tertiary" to colors.tertiary, "on-tertiary" to colors.onTertiary,
            "tertiary-container" to colors.tertiaryContainer, "on-tertiary-container" to colors.onTertiaryContainer,
            "error" to colors.error, "on-error" to colors.onError,
            "error-container" to colors.errorContainer, "on-error-container" to colors.onErrorContainer,
            "surface" to colors.surface, "on-surface" to colors.onSurface, "on-surface-variant" to colors.onSurfaceVariant,
            "surface-container-lowest" to colors.surfaceContainerLowest, "surface-container-low" to colors.surfaceContainerLow,
            "surface-container" to colors.surfaceContainer, "surface-container-high" to colors.surfaceContainerHigh,
            "surface-container-highest" to colors.surfaceContainerHighest,
            "outline" to colors.outline, "outline-variant" to colors.outlineVariant,
          ).forEach { (name, color) -> put(name, color.css()) }
        },
      )
    }.toString()
  }
  val call = "renderArtifact(${JsonPrimitive(if (sites != null) "Page" else artifact.kind.name)}, ${JsonPrimitive(artifact.source)}, $theme)"
  Box(modifier) {
  AndroidView(
    modifier = Modifier.fillMaxSize().alpha(if (ready) 1f else 0f).testTag("artifact-webview"),
    factory = { context ->
      val assets = WebViewAssetLoader.Builder()
        .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
        .build()
      WebView(context).apply {
        setBackgroundColor(colors.surface.toArgb())
        settings.apply {
          javaScriptEnabled = true
          allowFileAccess = false
          allowContentAccess = false
          domStorageEnabled = false
          databaseEnabled = false
          javaScriptCanOpenWindowsAutomatically = false
          setSupportMultipleWindows(false)
          setGeolocationEnabled(false)
          mediaPlaybackRequiresUserGesture = true
          builtInZoomControls = true
          displayZoomControls = false
        }
        webViewClient = object : WebViewClientCompat() {
          override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
            val url = request.url
            val ours = url.toString().startsWith(ASSETS)
            return (if (ours) assets.shouldInterceptRequest(url) else if (url.host == ASSETS_HOST) null else sites?.answer(request))
              ?: WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), "".byteInputStream())
          }

          override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url
            if (request.hasGesture() && request.isForMainFrame && url.scheme == "https") {
              runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url.toString()))) }
            }
            return true
          }

          // A page that crashes its renderer must not take the app with it.
          override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
            onCrash()
            return true
          }

          override fun onPageFinished(view: WebView, url: String) {
            if (!url.startsWith(ASSETS)) return
            view.evaluateJavascript(call, null)
            // Shown once drawn, so it never flashes half-styled. The app reads the page; the
            // page has no way to reach the app.
            fun poll(tries: Int) {
              view.evaluateJavascript("document.body.dataset.ready === '1'") { done ->
                if (done == "true" || tries <= 0) onReady() else view.postDelayed({ poll(tries - 1) }, 50)
              }
            }
            poll(100)
            // A widget's height and sends, read by the app; the page has no way in.
            if (onWidget != null) {
              fun watch() {
                if (!view.isAttachedToWindow && view.parent == null) return
                view.evaluateJavascript("window.takeWidgetState ? takeWidgetState() : ''") { raw ->
                  runCatching {
                    val o = io.github.rashkash103.hermes.core.rpc.GatewayJson.parseToJsonElement(
                      io.github.rashkash103.hermes.core.rpc.GatewayJson.parseToJsonElement(raw).let { (it as JsonPrimitive).content },
                    ) as kotlinx.serialization.json.JsonObject
                    val h = (o["height"] as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt() ?: 0
                    val sends = (o["sends"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
                    onWidget(h, sends)
                  }
                }
                view.postDelayed({ watch() }, 300)
              }
              watch()
            }
          }
        }
        loadUrl(ASSETS + if (sites != null) "page.html" else "view.html")
      }
    },
    onRelease = { it.destroy() },
  )
  if (!ready) LoadingIndicator(Modifier.align(Alignment.Center))
  }
}

private fun Color.css(): String = "#%06X".format(toArgb() and 0xFFFFFF)

/** [given], with its content read from the plugin when it's a kept one, named without any. */
@Composable
internal fun rememberLiveArtifact(given: Artifact): Artifact {
  val live = LocalLiveArtifacts.current
  var loaded by remember(given) { mutableStateOf(given) }
  val id = given.id
  if (given.source.isEmpty() && id != null && live != null) {
    androidx.compose.runtime.LaunchedEffect(given) { live.byId(id)?.let { loaded = it } }
  }
  return loaded
}
