package io.github.rashkash103.hermes.ui

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteItem
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.material3.adaptive.navigationsuite.rememberNavigationSuiteScaffoldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.ui.library.LibraryRoute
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

/** Settings' screens of Hermes itself: usage, what it learned, its soul, its plugins and MCP servers. */
@Serializable
data object UsageKey : NavKey

@Serializable
data object LearningKey : NavKey

@Serializable
data object SoulKey : NavKey

@Serializable
data object ExtensionsKey : NavKey

@Serializable
data object ActivityKey : NavKey

/** Providers' keys Hermes uses, which the phone may set. */
@Serializable
data object ApiKeysKey : NavKey

/** Custom model endpoints beyond Hermes' own providers. */
@Serializable
data object EndpointsKey : NavKey

@Serializable
data object VoiceKey : NavKey

@Serializable
data object BoardKey : NavKey

@Serializable
data object DesktopKey : NavKey

@Serializable
data object PhoneDeviceKey : NavKey

/** Developer options, and the turtle gallery in them. */
@Serializable
data object DeveloperKey : NavKey

@Serializable
data object TurtleGalleryKey : NavKey

@Serializable
data object CatalogKey : NavKey

@Serializable
data object JobsKey : NavKey

/** Every artifact Hermes has shown. */
@Serializable
data object LibraryKey : NavKey

/** Threads taken out of the list. */
@Serializable
data object ArchivedKey : NavKey

/** One routine's runs as a timeline. */
@Serializable
data class RoutineKey(
  val jobId: String,
  val name: String,
  val schedule: String,
  /** A run to show first and set apart: the one a notification was about. */
  val focus: String? = null,
) : NavKey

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
  /** A new thread made temporary as it opens. */
  val temporary: Boolean = false,
  /** A new thread that starts a call with Hermes as it opens. */
  val call: Boolean = false,
  /** What the list called it, shown until the thread is read. */
  val title: String? = null,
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
  val chatImages: io.github.rashkash103.hermes.data.ChatImages,
  val pullRequests: io.github.rashkash103.hermes.data.PullRequests,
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
    io.github.rashkash103.hermes.ui.components.LocalChatImages provides artifacts.chatImages,
    io.github.rashkash103.hermes.ui.components.LocalPullRequests provides artifacts.pullRequests,
  ) {
    PairedNavigationContent(onUnpair, openSession, onOpened, shared, onShared)
  }
}

/** The app's top-level places, each with its own back stack. */
enum class Tab(val label: String, val icon: Int, val selectedIcon: Int, val root: NavKey) {
  Threads("Threads", R.drawable.ic_forum, R.drawable.ic_forum_filled, ThreadsKey),
  Routines("Routines", R.drawable.ic_event_repeat, R.drawable.ic_event_repeat_filled, JobsKey),
  Library("Library", R.drawable.ic_collections_bookmark, R.drawable.ic_collections_bookmark_filled, LibraryKey),
  Settings("Settings", R.drawable.ic_settings, R.drawable.ic_settings_filled, SettingsKey),
}

/**
 * What NavDisplay shows for [tab]: Threads' stack, with the tab's own on top. Back from a tab's
 * first screen goes to Threads, Material's start place. A screen open in both (Memory, say) shows
 * only on the tab's stack, as NavDisplay needs each key once.
 */
internal fun shownStack(tab: Tab, stacks: Map<Tab, List<NavKey>>): List<NavKey> {
  val threads = stacks.getValue(Tab.Threads)
  if (tab == Tab.Threads) return threads
  val mine = stacks.getValue(tab)
  return threads.filterNot { it in mine } + mine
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
  val stacks: Map<Tab, NavBackStack<NavKey>> = Tab.entries.associateWith { rememberNavBackStack(it.root) }
  var tab by rememberSaveable { mutableStateOf(Tab.Threads) }
  // Set when the person picks a tab, so the change fades through rather than slides.
  var switching by remember { mutableStateOf(false) }
  val current = stacks.getValue(tab)
  val threads = stacks.getValue(Tab.Threads)
  fun select(next: Tab) {
    if (next == tab) {
      // Picking the tab you're on goes back to its first screen.
      val stack = stacks.getValue(next)
      while (stack.size > 1) stack.removeLastOrNull()
      return
    }
    switching = true
    tab = next
  }
  // Never pops a tab's first screen: two back events in a row (a double tap on a top-bar arrow, a
  // gesture racing a tap) would otherwise empty the stack, and NavDisplay throws on that.
  val pop: () -> Unit = {
    switching = false
    when {
      current.size > 1 -> current.removeLastOrNull()
      tab != Tab.Threads -> tab = Tab.Threads
    }
  }
  val push: (NavKey) -> Unit = { key ->
    switching = false
    current.add(key)
  }
  // A thread (or Memory) opened from the list replaces the open one (and its subagent): side by side, the
  // list is the way between threads, so they don't pile up behind the one shown.
  val open: (NavKey) -> Unit = { key ->
    switching = false
    while (threads.size > 1) threads.removeLastOrNull()
    threads.add(key)
  }
  val panes = rememberListDetailSceneStrategy<NavKey>()
  // From a notification: the thread on top of the list, replacing a thread already open.
  // A routine's run opens in its routine, at that run, rather than in a thread of its instructions.
  val runOpener = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel<RunOpenerViewModel>()
  LaunchedEffect(openSession) {
    if (openSession == null) return@LaunchedEffect
    val routine = runOpener.routineOf(openSession)
    if (routine != null) {
      val stack = stacks.getValue(Tab.Routines)
      while (stack.size > 1) stack.removeLastOrNull()
      stack.add(routine)
      switching = false
      tab = Tab.Routines
    } else {
      tab = Tab.Threads
      open(ThreadKey(openSession))
    }
    onOpened()
  }
  // Shared from another app: a new thread with the text in its composer, not sent until the person does.
  LaunchedEffect(shared) {
    if (shared == null) return@LaunchedEffect
    tab = Tab.Threads
    open(ThreadKey(null, draft = shared.draft, files = shared.files, shareId = System.nanoTime(), dictate = shared.dictate, temporary = shared.temporary))
    onShared()
  }
  NotificationPermission()
  val adaptive = currentWindowAdaptiveInfo()
  val suiteType = NavigationSuiteScaffoldDefaults.navigationSuiteType(adaptive)
  val bar = suiteType == NavigationSuiteType.ShortNavigationBarCompact || suiteType == NavigationSuiteType.ShortNavigationBarMedium ||
    suiteType == NavigationSuiteType.NavigationBar
  // On a phone the bar steps aside inside a tab (a thread needs the room for its composer); a rail
  // beside the panes stays.
  val suite = rememberNavigationSuiteScaffoldState()
  val atRoot = current.size == 1
  LaunchedEffect(atRoot, bar) { if (atRoot || !bar) suite.show() else suite.hide() }
  val memory = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel<NavigationBadgesViewModel>()
  val pendingMemory by memory.pendingMemory.collectAsStateWithLifecycle()
  NavigationSuiteScaffold(
    navigationSuiteType = suiteType,
    state = suite,
    navigationItems = {
      Tab.entries.forEach { t ->
        NavigationSuiteItem(
          selected = t == tab,
          onClick = { select(t) },
          icon = {
            BadgedBox(badge = { if (t == Tab.Settings && pendingMemory > 0) Badge { Text("$pendingMemory") } }) {
              Icon(painterResource(if (t == tab) t.selectedIcon else t.icon), contentDescription = null)
            }
          },
          label = { Text(t.label) },
          navigationSuiteType = suiteType,
          modifier = Modifier.testTag("tab-${t.name.lowercase()}"),
        )
      }
    },
  ) {
    // An artifact open anywhere (the Library, say) can go to its thread.
    androidx.compose.runtime.CompositionLocalProvider(
      io.github.rashkash103.hermes.ui.artifacts.LocalThreadOpener provides { id ->
        tab = Tab.Threads
        open(ThreadKey(id))
      },
    ) {
      PairedDisplay(shownStack(tab, stacks), switching, pop, push, open, { select(it) }, panes, onUnpair)
    }
  }
}

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
private fun PairedDisplay(
  backStack: List<NavKey>,
  switching: Boolean,
  pop: () -> Unit,
  push: (NavKey) -> Unit,
  open: (NavKey) -> Unit,
  select: (Tab) -> Unit,
  panes: androidx.navigation3.scene.SceneStrategy<NavKey>,
  onUnpair: () -> Unit,
) {
  // Unpairing from a thread's menu asks twice, as Settings does: one tap there used to unpair.
  var unpairing by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
  if (unpairing) {
    io.github.rashkash103.hermes.ui.settings.UnpairConfirm(onDismiss = { unpairing = false }, onUnpair = { unpairing = false; onUnpair() })
  }
  val askUnpair = { unpairing = true }
  // Forward slides in from the end and back slides out to it, on the theme's expressive springs
  // (Material's shared X axis), rather than Navigation 3's default crossfade. Changing tabs fades
  // through instead: the places are peers, not one on top of another.
  val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
  val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
  val forward = slideInHorizontally(spatial) { it / 4 } + fadeIn(effects) togetherWith
    slideOutHorizontally(spatial) { -it / 4 } + fadeOut(effects)
  val back = slideInHorizontally(spatial) { -it / 4 } + fadeIn(effects) togetherWith
    slideOutHorizontally(spatial) { it / 4 } + fadeOut(effects)
  val fast = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
  val through: ContentTransform = (fadeIn(effects) + scaleIn(MaterialTheme.motionScheme.defaultSpatialSpec(), initialScale = 0.96f)) togetherWith fadeOut(fast)
  NavDisplay(
    backStack = backStack,
    onBack = pop,
    transitionSpec = { if (switching) through else forward },
    popTransitionSpec = { if (switching) through else back },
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
          onOpen = { thread, isMain -> open(ThreadKey(thread.id, isMain, title = thread.label)) },
          onNewThread = { folder -> open(ThreadKey(null, folderId = folder)) },
          onCall = { folder -> open(ThreadKey(null, folderId = folder, call = true, shareId = System.nanoTime())) },
          onUnpair = askUnpair,
          onOpenMemory = { open(MemoryKey) },
          onOpenArchived = { push(ArchivedKey) },
          selectedId = backStack.filterIsInstance<ThreadKey>().lastOrNull()?.sessionId,
        )
      }
      entry<SettingsKey>(metadata = ListDetailSceneStrategy.listPane(detailPlaceholder = { NothingOpen(R.drawable.ic_settings, "Pick a setting.") })) {
        SettingsRoute(
          onBack = null,
          onUnpair = onUnpair,
          onDevices = { push(DevicesKey) },
          onMemory = { push(MemoryKey) },
          onUsage = { push(UsageKey) },
          onLearning = { push(LearningKey) },
          onSoul = { push(SoulKey) },
          onExtensions = { push(ExtensionsKey) },
          onActivity = { push(ActivityKey) },
          onDeveloper = { push(DeveloperKey) },
          onApiKeys = { push(ApiKeysKey) },
          onEndpoints = { push(EndpointsKey) },
          onVoice = { push(VoiceKey) },
          onBoard = { push(BoardKey) },
          onDesktop = { push(DesktopKey) },
          onPhoneDevice = { push(PhoneDeviceKey) },
        )
      }
      entry<ArchivedKey>(metadata = ListDetailSceneStrategy.listPane(detailPlaceholder = { NoThreadOpen() })) {
        io.github.rashkash103.hermes.ui.threads.ArchivedRoute(onBack = pop, onOpen = { push(ThreadKey(it.id, title = it.label)) })
      }
      entry<LibraryKey> {
        LibraryRoute()
      }
      entry<MemoryKey>(metadata = ListDetailSceneStrategy.detailPane()) {
        io.github.rashkash103.hermes.ui.memory.MemoryRoute(onBack = pop)
      }
      entry<UsageKey>(metadata = ListDetailSceneStrategy.detailPane()) {
        io.github.rashkash103.hermes.ui.admin.UsageRoute(onBack = pop)
      }
      entry<LearningKey>(metadata = ListDetailSceneStrategy.detailPane()) {
        io.github.rashkash103.hermes.ui.admin.LearningRoute(onBack = pop, onReview = { push(MemoryKey) })
      }
      entry<SoulKey>(metadata = ListDetailSceneStrategy.detailPane()) {
        io.github.rashkash103.hermes.ui.admin.SoulRoute(onBack = pop)
      }
      entry<BoardKey>(metadata = ListDetailSceneStrategy.detailPane()) {
        io.github.rashkash103.hermes.ui.admin.BoardRoute(onBack = pop)
      }
      entry<PhoneDeviceKey>(metadata = ListDetailSceneStrategy.detailPane()) {
        io.github.rashkash103.hermes.ui.device.PhoneDeviceRoute(onBack = pop)
      }
      entry<DesktopKey>(metadata = ListDetailSceneStrategy.detailPane()) {
        io.github.rashkash103.hermes.ui.admin.DesktopRoute(onBack = pop)
      }
      entry<VoiceKey>(metadata = ListDetailSceneStrategy.detailPane()) {
        io.github.rashkash103.hermes.ui.admin.VoiceSettingsRoute(onBack = pop)
      }
      entry<ApiKeysKey>(metadata = ListDetailSceneStrategy.detailPane()) {
        io.github.rashkash103.hermes.ui.admin.ApiKeysRoute(onBack = pop)
      }
      entry<EndpointsKey>(metadata = ListDetailSceneStrategy.detailPane()) {
        io.github.rashkash103.hermes.ui.admin.ModelEndpointsRoute(onBack = pop)
      }
      entry<DeveloperKey>(metadata = ListDetailSceneStrategy.detailPane()) {
        io.github.rashkash103.hermes.ui.settings.DeveloperRoute(onBack = pop, onTurtles = { push(TurtleGalleryKey) })
      }
      entry<TurtleGalleryKey>(metadata = ListDetailSceneStrategy.detailPane()) {
        io.github.rashkash103.hermes.ui.settings.TurtleGalleryScreen(onBack = pop)
      }
      entry<ActivityKey>(metadata = ListDetailSceneStrategy.detailPane()) {
        io.github.rashkash103.hermes.ui.admin.ActivityRoute(onBack = pop)
      }
      entry<ExtensionsKey>(metadata = ListDetailSceneStrategy.detailPane()) {
        io.github.rashkash103.hermes.ui.admin.ExtensionsRoute(onBack = pop, onBrowse = { push(CatalogKey) })
      }
      entry<CatalogKey>(metadata = ListDetailSceneStrategy.detailPane()) {
        io.github.rashkash103.hermes.ui.admin.CatalogRoute(onBack = pop)
      }
      entry<JobsKey>(metadata = ListDetailSceneStrategy.listPane(detailPlaceholder = { NothingOpen(R.drawable.ic_event_repeat, "Pick a routine to see its runs.") })) {
        io.github.rashkash103.hermes.ui.jobs.JobsRoute(
          onBack = null,
          onOpen = { job -> push(RoutineKey(job.id, job.name, job.schedule)) },
          // Hermes has no edit for a client to call: the person tells Hermes what to change, in a thread.
          onChange = { job ->
            select(Tab.Threads)
            open(ThreadKey(null, draft = changeRoutineDraft(job), shareId = System.nanoTime()))
          },
        )
      }
      entry<RoutineKey>(metadata = ListDetailSceneStrategy.detailPane()) { key ->
        io.github.rashkash103.hermes.ui.jobs.RoutineRoute(
          jobId = key.jobId,
          name = key.name,
          schedule = key.schedule,
          focus = key.focus,
          onBack = pop,
          onOpenRun = { push(ThreadKey(it)) },
        )
      }
      entry<DevicesKey>(metadata = ListDetailSceneStrategy.detailPane()) {
        DevicesRoute(onBack = pop)
      }
      entry<ThreadKey>(metadata = ListDetailSceneStrategy.detailPane()) { key ->
        ThreadRoute(
          sessionId = key.sessionId,
          isMain = key.isMain,
          title = key.title,
          folderId = key.folderId,
          initialText = key.draft.orEmpty(),
          sharedFiles = key.files,
          dictate = key.dictate,
          temporary = key.temporary,
          call = key.call,
          onBack = pop,
          onUnpair = askUnpair,
          onOpenSubagent = { session, agent -> push(SubagentKey(session, agent.id, agent.goal)) },
          onReviewMemory = { push(MemoryKey) },
          onWatchDesktop = { push(DesktopKey) },
          onOpenThread = { push(ThreadKey(it)) },
        )
      }
      entry<SubagentKey>(metadata = ListDetailSceneStrategy.extraPane()) { key ->
        SubagentRoute(sessionId = key.sessionId, subagentId = key.subagentId, goal = key.goal, onBack = pop)
      }
    },
  )
}

/** The pending memory count, for the Settings tab's badge. */
@dagger.hilt.android.lifecycle.HiltViewModel
class NavigationBadgesViewModel @javax.inject.Inject constructor(
  memory: io.github.rashkash103.hermes.data.MemoryReview,
) : androidx.lifecycle.ViewModel() {
  val pendingMemory: kotlinx.coroutines.flow.StateFlow<Int> = memory.state
    .map { it.writes.size }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
}

/** Where a notification about a thread goes when that thread is a routine's run. */
@dagger.hilt.android.lifecycle.HiltViewModel
class RunOpenerViewModel @javax.inject.Inject constructor(
  private val runs: io.github.rashkash103.hermes.data.RoutineRuns,
  private val jobs: io.github.rashkash103.hermes.data.ScheduledJobs,
) : androidx.lifecycle.ViewModel() {
  /** The routine [sessionId] is a run of, opened at that run; null for any other thread, or when
   *  Hermes doesn't answer soon (offline, say): then the thread opens as before. */
  suspend fun routineOf(sessionId: String): RoutineKey? = kotlinx.coroutines.withTimeoutOrNull(OPEN_WAIT_MS) {
    val jobId = runs.jobOf(sessionId) ?: return@withTimeoutOrNull null
    val job = jobs.list().getOrNull()?.firstOrNull { it.id == jobId }
    RoutineKey(jobId, job?.name ?: "Routine", job?.schedule.orEmpty(), focus = sessionId)
  }

  private companion object {
    const val OPEN_WAIT_MS = 4_000L
  }
}

/** Beside the list when no thread is open. */
@Composable
private fun NoThreadOpen() = NothingOpen(R.drawable.ic_forum, "Pick a thread, or start a new one.")

/** Beside a tab's list when nothing from it is open. */
@Composable
private fun NothingOpen(icon: Int, text: String) {
  Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxSize().testTag("no-thread-open")) {
    Column(
      Modifier.fillMaxSize().padding(32.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Icon(painterResource(icon), null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
      Text(text, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    }
  }
}

/** The start of a message asking Hermes to change a routine; the person finishes it. */
internal fun changeRoutineDraft(job: io.github.rashkash103.hermes.data.ScheduledJob): String =
  "Change my routine \"${job.name}\" (job ${job.id}): "
