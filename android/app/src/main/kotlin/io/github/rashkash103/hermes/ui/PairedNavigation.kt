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

/** Once paired: the thread list, and the threads opened from it. */
@Composable
fun PairedNavigation(onUnpair: () -> Unit, openSession: String? = null, onOpened: () -> Unit = {}) {
  val backStack = rememberNavBackStack(ThreadsKey)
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
    onBack = { backStack.removeLastOrNull() },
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
        SettingsRoute(onBack = { backStack.removeLastOrNull() }, onUnpair = onUnpair, onDevices = { backStack.add(DevicesKey) })
      }
      entry<DevicesKey> {
        DevicesRoute(onBack = { backStack.removeLastOrNull() })
      }
      entry<ThreadKey> { key ->
        ThreadRoute(
          sessionId = key.sessionId,
          isMain = key.isMain,
          folderId = key.folderId,
          onBack = { backStack.removeLastOrNull() },
          onUnpair = onUnpair,
        )
      }
    },
  )
}
