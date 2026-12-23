package io.github.rashkash103.hermes.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The threads made temporary on this phone (docs/temporary.md), for as long as the app runs: the
 * list leaves them out at once, rather than waiting for Hermes' flags, which a thread already
 * deleted no longer has.
 */
class TemporaryThreads {
  private val _ids = MutableStateFlow<Set<String>>(emptySet())
  val ids: StateFlow<Set<String>> = _ids.asStateFlow()

  fun add(id: String) = _ids.update { it + id }
}
