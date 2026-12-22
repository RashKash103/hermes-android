package io.github.rashkash103.hermes.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.rashkash103.hermes.R
import kotlin.math.max
import kotlinx.coroutines.launch

/**
 * Pictures full screen: swipe between them as pages, pinch or double-tap to zoom, drag to look
 * around a zoomed one, and tap to hide or show the controls. [load] gives page [i]'s picture
 * (null if it couldn't be read).
 */
@Composable
fun ImageViewer(
  count: Int,
  start: Int,
  describe: (Int) -> String,
  load: suspend (Int) -> ImageBitmap?,
  onDismiss: () -> Unit,
) {
  Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    ImageViewerContent(count, start, describe, load, onDismiss)
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ImageViewerContent(count: Int, start: Int, describe: (Int) -> String, load: suspend (Int) -> ImageBitmap?, onDismiss: () -> Unit) {
  val pager = rememberPagerState(initialPage = start.coerceIn(0, max(0, count - 1))) { count }
  var chrome by remember { mutableStateOf(true) }
  // A zoomed page keeps its drags; the pager pages only when the shown page is at its own size.
  var zoomed by remember { mutableStateOf(false) }
  Box(Modifier.fillMaxSize().background(Color.Black).testTag("image-viewer")) {
    HorizontalPager(pager, userScrollEnabled = !zoomed, beyondViewportPageCount = 1, modifier = Modifier.fillMaxSize()) { page ->
      var bitmap by remember(page) { mutableStateOf<ImageBitmap?>(null) }
      var failed by remember(page) { mutableStateOf(false) }
      LaunchedEffect(page) {
        bitmap = load(page)
        failed = bitmap == null
      }
      val shown = bitmap
      when {
        shown != null -> ZoomablePicture(
          shown,
          describe(page),
          active = pager.currentPage == page,
          onTap = { chrome = !chrome },
          onZoomed = { if (pager.currentPage == page) zoomed = it },
        )
        failed -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          Icon(painterResource(R.drawable.ic_image), "Couldn't load the picture", Modifier.size(48.dp), tint = Color.White.copy(alpha = 0.7f))
        }
        else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator() }
      }
    }
    AnimatedVisibility(chrome, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter)) {
      Row(
        Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).safeDrawingPadding().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(onClick = onDismiss, colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White), modifier = Modifier.testTag("image-viewer-close")) {
          Icon(painterResource(R.drawable.ic_close), "Close")
        }
        if (count > 1) {
          Text(
            "${pager.currentPage + 1} of $count",
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
            modifier = Modifier.padding(start = 8.dp).testTag("image-viewer-page"),
          )
        }
      }
    }
  }
}

/** One picture fit to the screen, zoomed from 1× to 5× around the fingers, and panned within its edges. */
@Composable
private fun ZoomablePicture(bitmap: ImageBitmap, description: String, active: Boolean, onTap: () -> Unit, onZoomed: (Boolean) -> Unit) {
  val scope = rememberCoroutineScope()
  val scale = remember { Animatable(1f) }
  val offset = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
  var box by remember { mutableStateOf(IntSize.Zero) }
  // A page swiped away comes back at its own size.
  LaunchedEffect(active) {
    if (!active) {
      scale.snapTo(1f)
      offset.snapTo(Offset.Zero)
    }
  }
  // The fitted picture's size on screen, for keeping a zoomed one's edges in view.
  fun fitted(): Size {
    if (box.width == 0 || box.height == 0) return Size.Zero
    val ratio = minOf(box.width.toFloat() / bitmap.width, box.height.toFloat() / bitmap.height)
    return Size(bitmap.width * ratio, bitmap.height * ratio)
  }
  fun bounded(o: Offset, s: Float): Offset {
    val f = fitted()
    val maxX = max(0f, (f.width * s - box.width) / 2)
    val maxY = max(0f, (f.height * s - box.height) / 2)
    return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
  }
  Image(
    bitmap,
    contentDescription = null,
    contentScale = ContentScale.Fit,
    modifier = Modifier
      .fillMaxSize()
      .onSizeChanged { box = it }
      .semantics { contentDescription = description }
      .pointerInput(bitmap) {
        detectTapGestures(
          onTap = { onTap() },
          onDoubleTap = { at ->
            scope.launch {
              if (scale.value > 1.01f) {
                launch { offset.animateTo(Offset.Zero) }
                scale.animateTo(1f)
                onZoomed(false)
              } else {
                val target = 2.5f
                // Keep the tapped point under the finger.
                val center = Offset(box.width / 2f, box.height / 2f)
                val to = bounded((center - at) * (target - 1f), target)
                launch { offset.animateTo(to) }
                scale.animateTo(target)
                onZoomed(true)
              }
            }
          },
        )
      }
      .pointerInput(bitmap) {
        awaitEachGesture {
          awaitFirstDown(requireUnconsumed = false)
          do {
            val event = awaitPointerEvent()
            val pinching = event.changes.count { it.pressed } > 1
            // At its own size, one finger belongs to the pager (and taps), not to panning.
            if (pinching || scale.value > 1.01f) {
              val zoom = event.calculateZoom()
              val pan = event.calculatePan()
              val centroid = event.calculateCentroid(useCurrent = true)
              val s = (scale.value * zoom).coerceIn(1f, 5f)
              val center = Offset(box.width / 2f, box.height / 2f)
              val focus = if (centroid == Offset.Unspecified) center else centroid
              // Zoom around the fingers: the point under them stays put.
              val o = (offset.value - (focus - center)) * (s / scale.value) + (focus - center) + pan
              scope.launch {
                scale.snapTo(s)
                offset.snapTo(if (s <= 1.01f) Offset.Zero else bounded(o, s))
              }
              onZoomed(s > 1.01f)
              event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
          } while (event.changes.any { it.pressed })
        }
      }
      .graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
        translationX = offset.value.x
        translationY = offset.value.y
      }
      .testTag("image-viewer-picture"),
  )
}
