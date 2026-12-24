package io.github.rashkash103.hermes.ui.admin

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.saveable.rememberSaveable

import android.graphics.BitmapFactory
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.DesktopFrame
import io.github.rashkash103.hermes.data.DesktopRepository
import io.github.rashkash103.hermes.data.DesktopStatus
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Hermes' desktop as the phone sees it: what Hermes says of it, and the newest grab of the screen. */
data class DesktopUiState(
  val status: DesktopStatus? = null,
  val picture: ImageBitmap? = null,
  /** When [picture] was grabbed, in the phone's clock. */
  val at: java.time.LocalTime? = null,
  /** A person drives it, so Hermes holds the picture back. */
  val held: Boolean = false,
  val error: String? = null,
  /** [picture] as Hermes sent it, to save. */
  val jpeg: ByteArray? = null,
) {
  override fun equals(other: Any?) = other is DesktopUiState && status == other.status && picture == other.picture && at == other.at &&
    held == other.held && error == other.error && jpeg.contentEquals(other.jpeg)
  override fun hashCode() = listOf(status, picture, at, held, error).hashCode() * 31 + jpeg.contentHashCode()
}

@HiltViewModel
class DesktopViewModel @Inject constructor(private val desktop: DesktopRepository) : ViewModel() {
  private val _state = MutableStateFlow(DesktopUiState())
  val state: StateFlow<DesktopUiState> = _state.asStateFlow()
  private var watching: Job? = null

  /** Grabs the screen once a second while the screen is shown; the status every ten grabs. */
  fun watch() {
    if (watching?.isActive == true) return
    watching = viewModelScope.launch {
      var n = 0
      while (isActive) {
        try {
          if (n % 10 == 0 || _state.value.status?.running != true) {
            val status = desktop.status()
            _state.update { it.copy(status = status, error = null) }
          }
          if (_state.value.status?.running == true) {
            when (val f = desktop.frame()) {
              is DesktopFrame.Picture -> {
                val bitmap = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(f.jpeg, 0, f.jpeg.size)?.asImageBitmap() }
                _state.update {
                  it.copy(
                    picture = bitmap ?: it.picture, at = if (bitmap != null) java.time.LocalTime.now() else it.at,
                    jpeg = if (bitmap != null) f.jpeg else it.jpeg, held = false, error = null,
                  )
                }
              }
              DesktopFrame.Held -> _state.update { it.copy(held = true, picture = null) }
              DesktopFrame.Off -> _state.update { it.copy(picture = null, held = false, status = it.status?.copy(running = false)) }
            }
          }
        } catch (e: kotlinx.coroutines.CancellationException) {
          throw e
        } catch (e: Exception) {
          _state.update { it.copy(error = e.message ?: "Couldn't reach Hermes") }
        }
        n++
        delay(if (_state.value.status?.running == true) 1_000 else 5_000)
      }
    }
  }

  fun stop() {
    watching?.cancel()
    watching = null
  }

  /** Saves the picture on screen to Photos, under Pictures/Hermes; says how it went. */
  fun save(context: android.content.Context, onDone: (String) -> Unit) {
    val jpeg = _state.value.jpeg ?: return onDone("There's no picture yet.")
    viewModelScope.launch {
      val saved = withContext(Dispatchers.IO) {
        runCatching {
          val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "hermes-desktop-${System.currentTimeMillis()}.jpg")
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Hermes")
          }
          val resolver = context.contentResolver
          val uri = resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
          resolver.openOutputStream(uri)!!.use { it.write(jpeg) }
        }.isSuccess
      }
      onDone(if (saved) "Saved to Photos." else "Couldn't save it.")
    }
  }
}

@Composable
fun DesktopRoute(onBack: () -> Unit, viewModel: DesktopViewModel = hiltViewModel()) {
  LifecycleResumeEffect(Unit) {
    viewModel.watch()
    onPauseOrDispose { viewModel.stop() }
  }
  val state by viewModel.state.collectAsStateWithLifecycle()
  val context = androidx.compose.ui.platform.LocalContext.current
  val snackbar = remember { androidx.compose.material3.SnackbarHostState() }
  val scope = androidx.compose.runtime.rememberCoroutineScope()
  DesktopScreen(state, onBack, snackbar = snackbar, onSave = { viewModel.save(context) { scope.launch { snackbar.showSnackbar(it) } } })
}

/** Hermes' desktop, to watch only: the phone sends it no keys or clicks. */
@Composable
fun DesktopScreen(
  state: DesktopUiState,
  onBack: () -> Unit,
  snackbar: androidx.compose.material3.SnackbarHostState? = null,
  onSave: () -> Unit = {},
) {
  var full by rememberSaveable { mutableStateOf(false) }
  if (full && state.picture != null) FullScreen(state.picture, state.at, onClose = { full = false })
  AdminScaffold("Desktop", "Hermes' screen, to watch", "desktop", onBack, false, {}, snackbar) {
    val status = state.status
    when {
      status == null && state.error == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator() }
      status == null -> Note(state.error.orEmpty())
      !status.supported -> Note("Hermes can't run a desktop where it is.")
      !status.installed -> Note(
        "Hermes has no desktop set up." +
          (if (status.missing.isNotEmpty()) " It needs ${io.github.rashkash103.hermes.data.joinedWithAnd(status.missing)}." else "") +
          " Once it has one, you can watch it here.",
      )
      state.held -> Note("Someone has taken over Hermes' desktop. The picture comes back when they hand it back.")
      !status.running -> Note(status.blocker?.let { "Hermes' desktop is off: $it" } ?: "Hermes' desktop is off. It starts when Hermes uses it.")
      else -> Screen(state.picture, state.at, status, state.error, onFull = { full = true }, onSave = onSave)
    }
  }
}

@Composable
private fun Note(text: String) {
  Column(
    Modifier.fillMaxSize().padding(32.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Icon(painterResource(R.drawable.ic_desktop), null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("desktop-note"))
  }
}

@Composable
private fun Screen(picture: ImageBitmap?, at: java.time.LocalTime?, status: DesktopStatus, error: String?, onFull: () -> Unit, onSave: () -> Unit) {
  Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      val pulse by rememberInfiniteTransition(label = "live").animateFloat(0.35f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "live")
      Box(Modifier.size(10.dp).alpha(if (error == null) pulse else 0.35f).clip(CircleShape).background(if (error == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline))
      Text(if (error == null) "Live" else "Reconnecting…", style = MaterialTheme.typography.labelLarge, modifier = Modifier.testTag("desktop-live"))
      Text("· Watching only" + (status.geometry?.let { " · $it" } ?: ""), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    val ratio = picture?.let { it.width.toFloat() / it.height } ?: (16f / 10f)
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth().aspectRatio(ratio)) {
      if (picture == null) {
        Box(contentAlignment = Alignment.Center) { LoadingIndicator() }
      } else {
        ZoomablePicture(picture, at, Modifier.fillMaxSize().testTag("desktop-picture"))
      }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      androidx.compose.material3.FilledTonalButton(onClick = onFull, enabled = picture != null, modifier = Modifier.testTag("desktop-full")) {
        Icon(painterResource(R.drawable.ic_fullscreen), null, Modifier.size(18.dp))
        androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
        Text("Full screen")
      }
      androidx.compose.material3.OutlinedButton(onClick = onSave, enabled = picture != null, modifier = Modifier.testTag("desktop-save")) {
        Icon(painterResource(R.drawable.ic_download), null, Modifier.size(18.dp))
        androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
        Text("Save picture")
      }
    }
    Text(
      "Pinch or double-tap to zoom. The phone only watches: to work on the desktop, ask Hermes in a thread.",
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

/** The picture, zoomed by pinching (1 to 4 times) or by a double tap, which also zooms back out. Never sends a touch to Hermes. */
@Composable
private fun ZoomablePicture(picture: ImageBitmap, at: java.time.LocalTime?, modifier: Modifier = Modifier) {
  var scale by remember { mutableFloatStateOf(1f) }
  var offset by remember { mutableStateOf(Offset.Zero) }
  var size by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
  fun clamp(o: Offset): Offset {
    val maxX = size.width * (scale - 1) / 2
    val maxY = size.height * (scale - 1) / 2
    return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
  }
  val zoom = rememberTransformableState { z, pan, _ ->
    scale = (scale * z).coerceIn(1f, 4f)
    offset = if (scale == 1f) Offset.Zero else clamp(offset + pan)
  }
  Image(
    picture,
    // When it was grabbed, so a screen reader can tell an old picture from a new one.
    contentDescription = "Hermes' desktop" + (at?.let { ", as of " + it.withNano(0) } ?: ""),
    contentScale = ContentScale.Fit,
    modifier = modifier
      .onSizeChanged { size = it }
      .pointerInput(Unit) {
        detectTapGestures(onDoubleTap = { at ->
          if (scale > 1f) {
            scale = 1f
            offset = Offset.Zero
          } else {
            // Twice as close, on the place tapped.
            scale = 2f
            offset = clamp(Offset(size.width / 2f - at.x, size.height / 2f - at.y) * 2f)
          }
        })
      }
      .transformable(zoom)
      .graphicsLayer {
        scaleX = scale
        scaleY = scale
        translationX = offset.x
        translationY = offset.y
      },
  )
}

/** The picture alone, on black, turned to landscape while it's open. */
@Composable
private fun FullScreen(picture: ImageBitmap, at: java.time.LocalTime?, onClose: () -> Unit) {
  val activity = androidx.activity.compose.LocalActivity.current
  androidx.compose.runtime.DisposableEffect(activity) {
    val before = activity?.requestedOrientation
    activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    onDispose { before?.let { activity.requestedOrientation = it } }
  }
  androidx.compose.ui.window.Dialog(onDismissRequest = onClose, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black).testTag("desktop-fullscreen")) {
      ZoomablePicture(picture, at, Modifier.fillMaxSize())
      androidx.compose.material3.FilledTonalIconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(16.dp).testTag("desktop-fullscreen-close")) {
        Icon(painterResource(R.drawable.ic_close), "Close full screen")
      }
    }
  }
}

/** For previews: a desktop that's up, with [picture] on it. */
internal fun previewDesktop(picture: ImageBitmap?) = DesktopUiState(DesktopStatus(true, true, true, emptyList(), null, "1280x800", false), picture)

