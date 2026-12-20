package io.github.rashkash103.hermes.ui

import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import io.github.rashkash103.hermes.R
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

/** The memory writes Hermes staged for review. */
@Serializable
data object MemoryKey : NavKey

@Serializable
data object DevicesKey : NavKey

@Serializable
data object JobsKey : NavKey

/** One routine's runs as a timeline. */
@Serializable
data class RoutineKey(val jobId: String, val name: String, val schedule: String) : NavKey

/** A thread; [sessionId] null starts a new one. */
@Serializable
data class ThreadKey(
  val sessionId: String?,
  val isMain: Boolean = false,
  val folderId: String? = null,
  /** A new thread's composer starts with this, e.g. text shared from another app. */
  val draft: String? = null,
  /** Files (content:// URIs) a new thread attaches when it opens. */
  val files: List<String> = emptyList(),
  /** Tells apart two shares with the same content, so each opens its own thread. */
  val shareId: Long? = null,
  /** A new thread that opens listening for dictation. */
  val dictate: Boolean = false,
) : NavKey

/** One delegated child of [sessionId]'s thread. */
@Serializable
data class SubagentKey(val sessionId: String, val subagentId: String, val goal: String) : NavKey

/** Hands the paired app's artifact viewers their live source. */
@dagger.hilt.android.lifecycle.HiltViewModel
class LiveArtifactsViewModel @javax.inject.Inject constructor(
  val live: io.github.rashkash103.hermes.data.LiveArtifacts,
  val images: io.github.rashkash103.hermes.data.ArtifactImages,
  val forms: io.github.rashkash103.hermes.data.DashboardForms,
) : androidx.lifecycle.ViewModel()

/**
 * Once paired: the thread list, and the threads opened from it. On a wide window (an unfolded
 * foldable, a tablet) the list and the open thread sit side by side, and a subagent opens as a
 * third pane; folded, the same back stack shows one pane at a time.
 */
@Composable
fun PairedNavigation(
  onUnpair: () -> Unit,
  openSession: String? = null,
  onOpened: () -> Unit = {},
  shared: io.github.rashkash103.hermes.data.Shared? = null,
  onShared: () -> Unit = {},
) {
  val artifacts = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel<LiveArtifactsViewModel>()
  androidx.compose.runtime.CompositionLocalProvider(
    io.github.rashkash103.hermes.ui.artifacts.LocalLiveArtifacts provides artifacts.live,
    io.github.rashkash103.hermes.ui.artifacts.LocalArtifactImages provides artifacts.images,
    io.github.rashkash103.hermes.ui.artifacts.LocalDashboardForms provides artifacts.forms,
  ) {
    PairedNavigationContent(onUnpair, openSession, onOpened, shared, onShared)
  }
}

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
private fun PairedNavigationContent(
  onUnpair: () -> Unit,
  openSession: String?,
  onOpened: () -> Unit,
  shared: io.github.rashkash103.hermes.data.Shared?,
  onShared: () -> Unit,
) {
  val backStack = rememberNavBackStack(ThreadsKey)
  // Never pops the thread list: two back events in a row (a double tap on a top-bar arrow, a
  // gesture racing a tap) would otherwise empty the stack, and NavDisplay throws on that.
  val pop: () -> Unit = { if (backStack.size > 1) backStack.removeLastOrNull() }
  // A thread (or Memory) opened from the list replaces the open one (and its subagent): side by side, the
  // list is the way between threads, so they don't pile up behind the one shown.
  val open: (NavKey) -> Unit = { key ->
    while (backStack.size > 1 && backStack.last() !is ThreadsKey) backStack.removeLastOrNull()
    backStack.add(key)
  }
  val panes = rememberListDetailSceneStrategy<NavKey>()
  // From a notification: the thread on top of the list, replacing a thread already open.
  LaunchedEffect(openSession) {
    if (openSession == null) return@LaunchedEffect
    while (backStack.size > 1) backStack.removeLastOrNull()
    open(ThreadKey(openSession))
    onOpened()
  }
  // Shared from another app: a new thread with the text in its composer, not sent until the person does.
  LaunchedEffect(shared) {
    if (shared == null) return@LaunchedEffect
    open(ThreadKey(null, draft = shared.draft, files = shared.files, shareId = System.nanoTime(), dictate = shared.dictate))
    onShared()
  }
  NotificationPermission()
  // Forward slides in from the end and back slides out to it, on the theme's expressive springs
  // (Material's shared X axis), rather than Navigation 3's default crossfade.
  val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
  val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
  val forward = slideInHorizontally(spatial) { it / 4 } + fadeIn(effects) togetherWith
    slideOutHorizontally(spatial) { -it / 4 } + fadeOut(effects)
  val back = slideInHorizontally(spatial) { -it / 4 } + fadeIn(effects) togetherWith
    slideOutHorizontally(spatial) { it / 4 } + fadeOut(effects)
  NavDisplay(
    backStack = backStack,
    onBack = pop,
    transitionSpec = { forward },
    popTransitionSpec = { back },
    predictivePopTransitionSpec = { back },
    sceneStrategies = listOf(panes),
    entryDecorators = listOf(
      rememberSaveableStateHolderNavEntryDecorator(),
      // Each thread entry gets its own ThreadViewModel.
      rememberViewModelStoreNavEntryDecorator(),
    ),
    entryProvider = entryProvider {
      entry<ThreadsKey>(metadata = ListDetailSceneStrategy.listPane(detailPlaceholder = { NoThreadOpen() })) {
        ThreadListRoute(
          onOpen = { thread, isMain -> open(ThreadKey(thread.id, isMain)) },
          onNewThread = { folder -> open(ThreadKey(null, folderId = folder)) },
          onUnpair = onUnpair,
          onSettings = { backStack.add(SettingsKey) },
          onOpenMemory = { open(MemoryKey) },
          onOpenJobs = { open(JobsKey) },
          selectedId = backStack.filterIsInstance<ThreadKey>().lastOrNull()?.sessionId,
        )
      }
      entry<SettingsKey> {
        SettingsRoute(onBack = pop, onUnpair = onUnpair, onDevices = { backStack.add(DevicesKey) })
      }
      entry<MemoryKey>(metadata = ListDetailSceneStrategy.detailPane()) {
        io.github.rashkash103.hermes.ui.memory.MemoryRoute(onBack = pop)
      }
      entry<JobsKey>(metadata = ListDetailSceneStrategy.detailPane()) {
        io.github.rashkash103.hermes.ui.jobs.JobsRoute(
          onBack = pop,
          onOpen = { job -> backStack.add(RoutineKey(job.id, job.name, job.schedule)) },
          // Hermes has no edit for a client to call: the person tells Hermes what to change, in a thread.
          onChange = { job -> backStack.add(ThreadKey(null, draft = changeRoutineDraft(job), shareId = System.nanoTime())) },
        )
      }
      entry<RoutineKey>(metadata = ListDetailSceneStrategy.detailPane()) { key ->
        io.github.rashkash103.hermes.ui.jobs.RoutineRoute(
          jobId = key.jobId,
          name = key.name,
          schedule = key.schedule,
          onBack = pop,
          onOpenRun = { backStack.add(ThreadKey(it)) },
        )
      }
      entry<DevicesKey> {
        DevicesRoute(onBack = pop)
      }
      entry<ThreadKey>(metadata = ListDetailSceneStrategy.detailPane()) { key ->
        ThreadRoute(
          sessionId = key.sessionId,
          isMain = key.isMain,
          folderId = key.folderId,
          initialText = key.draft.orEmpty(),
          sharedFiles = key.files,
          dictate = key.dictate,
          onBack = pop,
          onUnpair = onUnpair,
          onOpenSubagent = { session, agent -> backStack.add(SubagentKey(session, agent.id, agent.goal)) },
          onReviewMemory = { backStack.add(MemoryKey) },
          onOpenThread = { backStack.add(ThreadKey(it)) },
        )
      }
      entry<SubagentKey>(metadata = ListDetailSceneStrategy.extraPane()) { key ->
        SubagentRoute(sessionId = key.sessionId, subagentId = key.subagentId, goal = key.goal, onBack = pop)
      }
    },
  )
}

/** Beside the list when no thread is open. */
@Composable
private fun NoThreadOpen() {
  Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxSize().testTag("no-thread-open")) {
    Column(
      Modifier.fillMaxSize().padding(32.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Icon(painterResource(R.drawable.ic_forum), null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
      Text("Pick a thread, or start a new one.", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    }
  }
}

/** The start of a message asking Hermes to change a routine; the person finishes it. */
internal fun changeRoutineDraft(job: io.github.rashkash103.hermes.data.ScheduledJob): String =
  "Change my routine \"${job.name}\" (job ${job.id}): "
