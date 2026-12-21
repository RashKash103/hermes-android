package io.github.rashkash103.hermes.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState

/**
 * Shows [value] (a snackbar) once, then calls [onShown] to clear it from the view model. Leaving the
 * screen part-way counts as shown: otherwise it would start over on every return. A newer value
 * taking its place is left alone, and shown in turn.
 */
@Composable
fun <T : Any> ShowOnce(value: T?, onShown: () -> Unit, show: suspend (T) -> Unit) {
  val latest by rememberUpdatedState(value)
  val clear by rememberUpdatedState(onShown)
  LaunchedEffect(value) {
    val showing = value ?: return@LaunchedEffect
    try {
      show(showing)
    } finally {
      if (latest == showing) clear()
    }
  }
}
