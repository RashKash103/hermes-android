package io.github.rashkash103.hermes.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Tells the bridge which thread is on screen, so this phone gets no push for it (PUT
 * /v1/devices/self/foreground). The bridge forgets a report after 90 s, so it is repeated while
 * the thread stays on screen; leaving it, or the app going to the background, clears it.
 */
class ForegroundReporter(
  private val send: suspend (sessionId: String?) -> Unit,
  scope: CoroutineScope,
  private val every: Duration = 60.seconds,
) {
  private val shown = MutableStateFlow<String?>(null)

  init {
    scope.launch {
      // Nothing to clear before the first thread is shown.
      shown.drop(1).collectLatest { id ->
        while (true) {
          runCatching { send(id) }
          if (id == null) break
          delay(every)
        }
      }
    }
  }

  /** [sessionId] is on screen now; null clears. */
  fun show(sessionId: String?) {
    shown.value = sessionId
  }

  fun isShown(sessionId: String) = shown.value == sessionId

  /**
   * [sessionId] is on screen over what was (a dashboard's form over the thread beneath it, say);
   * the returned call puts back what was, unless something else was shown since.
   */
  fun cover(sessionId: String): () -> Unit {
    val before = shown.value
    shown.value = sessionId
    return { shown.compareAndSet(sessionId, before) }
  }

  /** [sessionId] left the screen; another thread shown since is left alone. */
  fun hide(sessionId: String?) {
    shown.compareAndSet(sessionId, null)
  }
}
