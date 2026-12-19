package io.github.rashkash103.hermes.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import io.github.rashkash103.hermes.ui.settings.DevicesRoute
import io.github.rashkash103.hermes.ui.settings.SettingsRoute
import io.github.rashkash103.hermes.ui.thread.SubagentRoute
import io.github.rashkash103.hermes.ui.thread.ThreadRoute
import io.github.rashkash103.hermes.ui.threads.ThreadListRoute
import kotlinx.serialization.Serializable

@Serializable
data object ThreadsKey : NavKey

@Serializable
data object SettingsKey : NavKey

@Serializable
data object DevicesKey : NavKey

/** A thread; [sessionId] null starts a new one. */
@Serializable
data class ThreadKey(val sessionId: String?, val isMain: Boolean = false, val folderId: String? = null) : NavKey

/** One delegated child of [sessionId]'s thread. */
@Serializable
data class SubagentKey(val sessionId: String, val subagentId: String, val goal: String) : NavKey

/** Once paired: the thread list, and the threads opened from it. */
@Composable
fun PairedNavigation(onUnpair: () -> Unit, openSession: String? = null, onOpened: () -> Unit = {}) {
  val backStack = rememberNavBackStack(ThreadsKey)
  // Never pops the thread list: two back events in a row (a double tap on a top-bar arrow, a
  // gesture racing a tap) would otherwise empty the stack, and NavDisplay throws on that.
  val pop: () -> Unit = { if (backStack.size > 1) backStack.removeLastOrNull() }
  // From a notification: the thread on top of the list, replacing a thread already open.
  LaunchedEffect(openSession) {
    if (openSession == null) return@LaunchedEffect
    while (backStack.size > 1) backStack.removeLastOrNull()
    backStack.add(ThreadKey(openSession))
    onOpened()
  }
  NotificationPermission()
  NavDisplay(
    backStack = backStack,
    onBack = pop,
    entryDecorators = listOf(
      rememberSaveableStateHolderNavEntryDecorator(),
      // Each thread entry gets its own ThreadViewModel.
      rememberViewModelStoreNavEntryDecorator(),
    ),
    entryProvider = entryProvider {
      entry<ThreadsKey> {
        ThreadListRoute(
          onOpen = { thread, isMain -> backStack.add(ThreadKey(thread.id, isMain)) },
          onNewThread = { folder -> backStack.add(ThreadKey(null, folderId = folder)) },
          onUnpair = onUnpair,
          onSettings = { backStack.add(SettingsKey) },
        )
      }
      entry<SettingsKey> {
        SettingsRoute(onBack = pop, onUnpair = onUnpair, onDevices = { backStack.add(DevicesKey) })
      }
      entry<DevicesKey> {
        DevicesRoute(onBack = pop)
      }
      entry<ThreadKey> { key ->
        ThreadRoute(
          sessionId = key.sessionId,
          isMain = key.isMain,
          folderId = key.folderId,
          onBack = pop,
          onUnpair = onUnpair,
          onOpenSubagent = { session, agent -> backStack.add(SubagentKey(session, agent.id, agent.goal)) },
        )
      }
      entry<SubagentKey> { key ->
        SubagentRoute(sessionId = key.sessionId, subagentId = key.subagentId, goal = key.goal, onBack = pop)
      }
    },
  )
}
