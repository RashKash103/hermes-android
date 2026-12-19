package io.github.rashkash103.hermes.ui.thread

import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * In tabletop posture (half folded, hinge across the screen), the height from the top of the hinge
 * to the bottom of the window: the half lying flat, where the composer goes. Null otherwise.
 */
@Composable
fun tabletopFold(): Dp? {
  val posture = currentWindowAdaptiveInfo().windowPosture
  if (!posture.isTabletop) return null
  val hinge = posture.hingeList.firstOrNull { !it.isVertical && it.isSeparating } ?: return null
  val window = LocalWindowInfo.current.containerSize.height
  return with(LocalDensity.current) { (window - hinge.bounds.top).toDp() }.takeIf { it > 0.dp }
}
