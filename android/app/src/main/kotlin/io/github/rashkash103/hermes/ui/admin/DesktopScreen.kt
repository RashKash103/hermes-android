package io.github.rashkash103.hermes.ui.admin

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
)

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
                _state.update { it.copy(picture = bitmap ?: it.picture, at = if (bitmap != null) java.time.LocalTime.now() else it.at, held = false, error = null) }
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
}

@Composable
fun DesktopRoute(onBack: () -> Unit, viewModel: DesktopViewModel = hiltViewModel()) {
  LifecycleResumeEffect(Unit) {
    viewModel.watch()
    onPauseOrDispose { viewModel.stop() }
  }
  val state by viewModel.state.collectAsStateWithLifecycle()
  DesktopScreen(state, onBack)
}

/** Hermes' desktop, to watch only: the phone sends it no keys or clicks. */
@Composable
fun DesktopScreen(state: DesktopUiState, onBack: () -> Unit) {
  AdminScaffold("Desktop", "Hermes' screen, to watch", "desktop", onBack, false, {}) {
    val status = state.status
    when {
      status == null && state.error == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator() }
      status == null -> Note(state.error.orEmpty())
      !status.supported -> Note("Hermes can't run a desktop where it is.")
      !status.installed -> Note(
        "Hermes has no desktop set up." +
          (if (status.missing.isNotEmpty()) " It needs ${status.missing.joinToString(", ")}." else "") +
          " Once it has one, you can watch it here.",
      )
      state.held -> Note("Someone has taken over Hermes' desktop. The picture comes back when they hand it back.")
      !status.running -> Note(status.blocker?.let { "Hermes' desktop is off: $it" } ?: "Hermes' desktop is off. It starts when Hermes uses it.")
      else -> Screen(state.picture, state.at, status, state.error)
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
private fun Screen(picture: ImageBitmap?, at: java.time.LocalTime?, status: DesktopStatus, error: String?) {
  var scale by remember { mutableFloatStateOf(1f) }
  var offset by remember { mutableStateOf(Offset.Zero) }
  val zoom = rememberTransformableState { z, pan, _ ->
    scale = (scale * z).coerceIn(1f, 4f)
    offset = if (scale == 1f) Offset.Zero else offset + pan
  }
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
        Image(
          picture,
          // When it was grabbed, so a screen reader can tell an old picture from a new one.
          contentDescription = "Hermes' desktop" + (at?.let { ", as of " + it.withNano(0) } ?: ""),
          contentScale = ContentScale.Fit,
          modifier = Modifier.fillMaxSize().transformable(zoom).graphicsLayer {
            scaleX = scale
            scaleY = scale
            translationX = offset.x
            translationY = offset.y
          }.testTag("desktop-picture"),
        )
      }
    }
    Text(
      "Pinch to zoom. The phone only watches: to work on the desktop, ask Hermes in a thread.",
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

/** For previews: a desktop that's up, with [picture] on it. */
internal fun previewDesktop(picture: ImageBitmap?) = DesktopUiState(DesktopStatus(true, true, true, emptyList(), null, "1280x800", false), picture)

