package io.github.rashkash103.hermes.ui.admin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.togetherWith
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.AdminEdits
import io.github.rashkash103.hermes.data.AdminRepository
import io.github.rashkash103.hermes.data.EditOutcome
import io.github.rashkash103.hermes.data.HermesUsage
import io.github.rashkash103.hermes.data.AuditEntry
import io.github.rashkash103.hermes.data.CatalogPage
import io.github.rashkash103.hermes.data.CatalogPlugin
import io.github.rashkash103.hermes.data.CatalogReadme
import io.github.rashkash103.hermes.data.PluginKey
import io.github.rashkash103.hermes.data.InstallRequest
import io.github.rashkash103.hermes.data.InstalledPlugin
import io.github.rashkash103.hermes.data.InstallerInfo
import io.github.rashkash103.hermes.data.LearnedDetail
import io.github.rashkash103.hermes.data.Learning
import io.github.rashkash103.hermes.data.McpServer
import io.github.rashkash103.hermes.data.MemoryStatus
import io.github.rashkash103.hermes.data.Soul
import io.github.rashkash103.hermes.ui.artifacts.DashboardView
import javax.inject.Inject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Something read from Hermes: on its way, there, or not (with why). */
sealed interface Loadable<out T> {
  data object Loading : Loadable<Nothing>
  data class Ready<T>(val value: T) : Loadable<T>
  data class Failed(val message: String) : Loadable<Nothing>
}

/** What the Memory & learning screen shows. */
data class LearningState(val learning: Learning, val status: MemoryStatus?)

/** What the Plugins & MCP screen shows. [installer] is null until known, and blank for a bridge too old to install. */
data class ExtensionsState(val plugins: List<InstalledPlugin>, val servers: List<McpServer>, val installer: InstallerInfo? = InstallerInfo()) {
  val canChange: Boolean get() = installer != null && installer.installer.isNotBlank()
}

/** The plugin catalog's search: what's asked, what came back so far, and whether more is coming. */
data class CatalogState(
  val query: String = "",
  val category: String = "",
  val entries: List<CatalogPlugin> = emptyList(),
  val total: Int = 0,
  val categories: Map<String, Int> = emptyMap(),
  val loading: Boolean = true,
  val error: String? = null,
) {
  val more: Boolean get() = entries.size < total
}

/** Where installing a catalog plugin stands: the plugin page shows it, then the page for how it went. */
sealed interface CatalogInstall {
  data object Idle : CatalogInstall

  /** Sent (or waiting for biometrics): the button shows it's working. */
  data class Working(val name: String) : CatalogInstall

  /** Installed or proposed: [url] is the proposal to review, when there is one. */
  data class Done(val name: String, val message: String, val url: String?, val proposed: Boolean) : CatalogInstall

  data class Failed(val name: String, val message: String) : CatalogInstall
}

/** An MCP server's sign-in: [name], and how far it got. */
data class SignInState(val name: String, val phase: Phase) {
  sealed interface Phase {
    data object Starting : Phase

    /** The sign-in page is open; [catches] if the phone hears the browser come back on its own. */
    data class Waiting(val authUrl: String, val catches: Boolean) : Phase

    data object Finishing : Phase

    data class Failed(val why: String) : Phase
  }
}

/** One line for the snackbar, with a link to open when a change was proposed somewhere. */
data class Notice(val text: String, val url: String? = null)

@HiltViewModel
class AdminViewModel @Inject constructor(
  private val repo: AdminRepository,
  private val edits: AdminEdits,
  private val signer: io.github.rashkash103.hermes.data.McpSignIn,
) : ViewModel() {
  /** One line for the snackbar after an edit: what happened, or why nothing did. */
  private val _notice = MutableSharedFlow<Notice>(extraBufferCapacity = 4)
  val notice: SharedFlow<Notice> = _notice.asSharedFlow()
  private val _busy = MutableStateFlow(false)
  val busy: StateFlow<Boolean> = _busy.asStateFlow()

  /** Runs an edit, says how it went, and on success (or a stale one) [reload]s. True when it was made. */
  private suspend fun edit(
    done: String,
    reload: () -> Unit,
    /** False where the screen itself says it worked; failures still show. */
    announce: Boolean = true,
    made: (EditOutcome) -> Unit = {},
    block: suspend () -> EditOutcome,
  ): Boolean {
    _busy.value = true
    val outcome = try {
      block()
    } finally {
      _busy.value = false
    }
    when (outcome) {
      EditOutcome.Done -> if (announce) _notice.tryEmit(Notice(done))
      is EditOutcome.Installed -> if (announce) _notice.tryEmit(Notice(outcome.message.ifBlank { done }, outcome.url))
      EditOutcome.Cancelled -> Unit
      is EditOutcome.Stale -> _notice.tryEmit(Notice("It changed elsewhere, so nothing was saved. Here's the latest."))
      is EditOutcome.Failed -> _notice.tryEmit(Notice(outcome.message))
    }
    val worked = outcome == EditOutcome.Done || outcome is EditOutcome.Installed
    if (worked) made(outcome)
    if (worked || outcome is EditOutcome.Stale) reload()
    return worked
  }

  /** Adds, removes or switches an MCP server or plugin; [onDone] runs once it's made or proposed. */
  fun install(request: InstallRequest, onDone: () -> Unit = {}) {
    val proposes = (_extensions.value as? Loadable.Ready)?.value?.installer?.proposes == true
    viewModelScope.launch {
      if (edit("Done.", ::loadExtensions) { edits.install(request, proposes) }) onDone()
    }
  }

  /** Saves [text] as the soul; [onSaved] runs once it's saved. */
  fun saveSoul(base: Soul, text: String, onSaved: () -> Unit) {
    viewModelScope.launch {
      if (edit("Saved. New threads use it.", ::loadSoul) { edits.saveSoul(text, base.sha256) }) onSaved()
    }
  }

  fun editMemory(detail: LearnedDetail, content: String) {
    viewModelScope.launch {
      if (edit("Hermes remembers it this way now.", ::loadLearning) { edits.editMemory(detail.id, content) }) closeDetail()
    }
  }

  fun forgetMemory(detail: LearnedDetail) {
    viewModelScope.launch {
      if (edit("Hermes forgot it.", ::loadLearning) { edits.forgetMemory(detail.id, detail.content) }) closeDetail()
    }
  }

  fun pauseCurator(paused: Boolean) {
    viewModelScope.launch {
      edit(if (paused) "The curator is paused." else "The curator is back on.", ::loadLearning) { edits.pauseCurator(paused) }
    }
  }

  private val _usage = MutableStateFlow<Loadable<HermesUsage>>(Loadable.Loading)
  val usage: StateFlow<Loadable<HermesUsage>> = _usage.asStateFlow()
  private val _learning = MutableStateFlow<Loadable<LearningState>>(Loadable.Loading)
  val learning: StateFlow<Loadable<LearningState>> = _learning.asStateFlow()
  private val _soul = MutableStateFlow<Loadable<Soul>>(Loadable.Loading)
  val soul: StateFlow<Loadable<Soul>> = _soul.asStateFlow()
  private val _extensions = MutableStateFlow<Loadable<ExtensionsState>>(Loadable.Loading)
  val extensions: StateFlow<Loadable<ExtensionsState>> = _extensions.asStateFlow()
  private val _detail = MutableStateFlow<Loadable<LearnedDetail>?>(null)
  val detail: StateFlow<Loadable<LearnedDetail>?> = _detail.asStateFlow()

  private fun <T> load(into: MutableStateFlow<Loadable<T>>, block: suspend () -> T) {
    viewModelScope.launch {
      if (into.value !is Loadable.Ready) into.value = Loadable.Loading
      into.value = try {
        Loadable.Ready(block())
      } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      } catch (e: Exception) {
        Loadable.Failed(e.message ?: "Couldn't reach Hermes")
      }
    }
  }

  fun loadUsage(days: Int) = load(_usage) { repo.usage(days) }

  fun loadLearning() = load(_learning) { LearningState(repo.learning(), runCatching { repo.memoryStatus() }.getOrNull()) }

  fun loadSoul() = load(_soul) { repo.soul() }

  private val _board = MutableStateFlow<Loadable<io.github.rashkash103.hermes.data.KanbanBoard>>(Loadable.Loading)
  val board: StateFlow<Loadable<io.github.rashkash103.hermes.data.KanbanBoard>> = _board.asStateFlow()

  fun loadBoard(slug: String?) = load(_board) { repo.kanban(slug) }

  private val _activity = MutableStateFlow<Loadable<List<AuditEntry>>>(Loadable.Loading)
  val activity: StateFlow<Loadable<List<AuditEntry>>> = _activity.asStateFlow()

  private val _rules = MutableStateFlow<io.github.rashkash103.hermes.data.ApprovalRules?>(null)
  val rules: StateFlow<io.github.rashkash103.hermes.data.ApprovalRules?> = _rules.asStateFlow()

  fun loadActivity() {
    load(_activity) { edits.activity() }
    viewModelScope.launch { _rules.value = runCatching { repo.approvalRules() }.getOrNull() }
  }

  fun loadExtensions() = load(_extensions) { ExtensionsState(repo.plugins(), repo.mcpServers(), edits.installer()) }

  private val _signIn = MutableStateFlow<SignInState?>(null)

  /** An MCP server's sign-in in flight, for its sheet. */
  val signIn: StateFlow<SignInState?> = _signIn.asStateFlow()
  private var signInJob: kotlinx.coroutines.Job? = null
  private var pasted: kotlinx.coroutines.CompletableDeferred<io.github.rashkash103.hermes.data.Redirect>? = null

  /**
   * Signs Hermes in to OAuth MCP server [name]. Hermes makes the sign-in page; the browser comes back
   * to a receiver on the phone's own loopback (or the address it ended on is pasted), and Hermes
   * takes the code and keeps the tokens.
   */
  fun signIn(name: String) {
    signInJob?.cancel()
    signInJob = viewModelScope.launch {
      _signIn.value = SignInState(name, SignInState.Phase.Starting)
      var catcher: io.github.rashkash103.hermes.data.LoopbackCatcher? = null
      var start: io.github.rashkash103.hermes.data.SignInStart? = null
      try {
        catcher = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { io.github.rashkash103.hermes.data.LoopbackCatcher.open() }
        start = signer.start(name, catcher.redirectUri)
        // A server set up with its own client may name a fixed loopback port: listen there instead.
        val back = start.redirectUri
        // An auth page that names no redirect at all goes back to the one Hermes was given: ours.
        val port = io.github.rashkash103.hermes.data.SignInStart.loopbackPort(back)
        if (back != null && port != catcher.port) {
          catcher.close()
          catcher = port?.let { p ->
            runCatching { io.github.rashkash103.hermes.data.LoopbackCatcher.open(p, localhost = back.orEmpty().contains("localhost")) }.getOrNull()
          }
        }
        val paste = kotlinx.coroutines.CompletableDeferred<io.github.rashkash103.hermes.data.Redirect>().also { pasted = it }
        _signIn.value = SignInState(name, SignInState.Phase.Waiting(start.authUrl, catches = catcher != null))
        val listening = catcher
        val redirect = kotlinx.coroutines.withTimeoutOrNull(10 * 60_000L) {
          kotlinx.coroutines.coroutineScope {
            val caught = listening?.let { c -> async { c.await() } }
            val r = kotlinx.coroutines.selects.select<io.github.rashkash103.hermes.data.Redirect?> {
              caught?.onAwait { it }
              paste.onAwait { it }
            }
            caught?.cancel()
            r
          }
        }
        when {
          redirect == null -> fail(name, start, "The sign-in timed out. Try again.")
          start.state != null && redirect.state != start.state -> fail(name, start, "That address is from another sign-in. Start again, and paste the address this one ends on.")
          else -> {
            _signIn.value = SignInState(name, SignInState.Phase.Finishing)
            signer.finish(name, start.sessionId, redirect)?.let { return@launch fail(name, start, it) }
            if (redirect.error != null) return@launch fail(name, start, "The sign-in was turned down (${redirect.error}).")
            repeat(90) {
              val (status, why) = signer.poll(name, start.sessionId)
              when (status) {
                "approved" -> {
                  _signIn.value = null
                  _notice.tryEmit(Notice("Hermes is signed in to $name."))
                  loadExtensions()
                  return@launch
                }
                "error" -> return@launch fail(name, null, why ?: "Hermes couldn't finish the sign-in.")
              }
              kotlinx.coroutines.delay(1_000)
            }
            fail(name, start, "Hermes didn't finish the sign-in in time.")
          }
        }
      } catch (e: kotlinx.coroutines.CancellationException) {
        start?.let { s -> kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { signer.cancel(name, s.sessionId) } }
        throw e
      } catch (e: Exception) {
        fail(name, start, e.message ?: "Couldn't reach Hermes")
      } finally {
        catcher?.close()
        pasted = null
      }
    }
  }

  private suspend fun fail(name: String, start: io.github.rashkash103.hermes.data.SignInStart?, why: String) {
    start?.let { signer.cancel(name, it.sessionId) }
    _signIn.value = SignInState(name, SignInState.Phase.Failed(why))
  }

  /** The address the browser ended on, pasted: false if it carries no sign-in. */
  fun pasteRedirect(text: String): Boolean {
    val r = io.github.rashkash103.hermes.data.Redirect.parse(text) ?: return false
    return pasted?.complete(r) == true
  }

  fun cancelSignIn() {
    signInJob?.cancel()
    signInJob = null
    _signIn.value = null
  }

  private val _apiKeys = MutableStateFlow<Loadable<ApiKeysState>>(Loadable.Loading)

  /** Hermes' own keys the phone may set, and how changes are made. */
  val apiKeys: StateFlow<Loadable<ApiKeysState>> = _apiKeys.asStateFlow()

  fun loadApiKeys() = load(_apiKeys) { ApiKeysState(repo.hermesKeys(), edits.installer()) }

  private val _voice = MutableStateFlow<Loadable<VoiceState>>(Loadable.Loading)

  /** Hermes' voice settings, for the Voice screen. */
  val voice: StateFlow<Loadable<VoiceState>> = _voice.asStateFlow()

  fun loadVoice() = load(_voice) {
    val (settings, managed) = repo.voiceSettings()
    // An older plugin without Hermes' keys still has its voice settings.
    val keys = runCatching { repo.hermesKeys() }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it else emptyList() }
    VoiceState(settings, edits.installer(), managed, keys)
  }

  /**
   * Saves (or proposes) the voice setup: [settings] and the picked providers' [keys], as one change
   * after biometrics. A bridge too old to take keys with voice settings gets the keys first, on their own.
   */
  fun setVoice(settings: Map<String, String>, keys: Map<String, String>, onDone: (VoiceDone) -> Unit = {}) {
    val info = (_voice.value as? Loadable.Ready)?.value?.installer ?: return
    val requests = if (info.voiceKeys || keys.isEmpty()) {
      listOf(InstallRequest.voice(settings, keys))
    } else {
      listOf(InstallRequest.hermesKeys(keys)) + (InstallRequest.voice(settings)?.let(::listOf) ?: emptyList())
    }
    if (requests.any { it == null }) return
    viewModelScope.launch {
      val installed = mutableListOf<EditOutcome.Installed>()
      for ((i, r) in requests.withIndex()) {
        val last = i == requests.lastIndex
        if (!edit("Saved.", if (last) ::loadVoice else ({}), announce = false, made = { (it as? EditOutcome.Installed)?.let(installed::add) }) {
            edits.install(r!!, info.proposes)
          }
        ) {
          return@launch
        }
      }
      onDone(VoiceDone(info.proposes || installed.any { it.proposed }, keys.isNotEmpty(), installed.mapNotNull { it.url }.distinct()))
    }
  }

  /** Sets Hermes' own keys through the installer; [onDone] runs once they're saved or proposed. */
  fun setApiKeys(request: InstallRequest, onDone: () -> Unit = {}) {
    val proposes = (_apiKeys.value as? Loadable.Ready)?.value?.installer?.proposes == true
    viewModelScope.launch {
      if (edit("Done.", ::loadApiKeys) { edits.install(request, proposes) }) onDone()
    }
  }

  private val _endpoints = MutableStateFlow<Loadable<EndpointsState>>(Loadable.Loading)

  /** Hermes' custom model endpoints, and how changes to them are made. */
  val endpoints: StateFlow<Loadable<EndpointsState>> = _endpoints.asStateFlow()

  fun loadEndpoints() = load(_endpoints) {
    val got = repo.endpoints()
    EndpointsState(got?.first.orEmpty(), edits.installer(), got?.second == true, supported = got != null)
  }

  /** Adds, changes or removes one of the phone's model endpoints, after biometrics; [onDone] once it's made or proposed. */
  fun setEndpoint(request: InstallRequest, onDone: () -> Unit = {}) {
    val proposes = (_endpoints.value as? Loadable.Ready)?.value?.installer?.proposes == true
    val done = if (request.action == InstallRequest.Action.REMOVE) "Removed." else "Saved. Its models are in the picker."
    viewModelScope.launch {
      if (edit(done, ::loadEndpoints) { edits.install(request, proposes) }) onDone()
    }
  }

  private val _pluginKeys = MutableStateFlow<Loadable<List<PluginKey>>?>(null)

  /** The keys of the plugin whose Keys sheet is open, or null when none is. */
  val pluginKeys: StateFlow<Loadable<List<PluginKey>>?> = _pluginKeys.asStateFlow()
  private var keysJob: kotlinx.coroutines.Job? = null

  /** Reads which keys plugin [name] asks for, or forgets them for null. */
  fun loadPluginKeys(name: String?) {
    keysJob?.cancel()
    _pluginKeys.value = if (name == null) null else Loadable.Loading
    if (name == null) return
    keysJob = viewModelScope.launch {
      _pluginKeys.value = try {
        Loadable.Ready(repo.pluginKeys(name))
      } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      } catch (e: Exception) {
        Loadable.Failed(e.message ?: "Couldn't reach Hermes")
      }
    }
  }

  private val _catalog = MutableStateFlow(CatalogState())
  val catalog: StateFlow<CatalogState> = _catalog.asStateFlow()
  private var catalogJob: kotlinx.coroutines.Job? = null

  /** Searches the catalog afresh for [query] in [category]; [delayMs] lets typing settle first. */
  fun searchCatalog(query: String = _catalog.value.query, category: String = _catalog.value.category, delayMs: Long = 0) {
    _catalog.update { it.copy(query = query, category = category, loading = true, error = null) }
    catalogJob?.cancel()
    catalogJob = viewModelScope.launch {
      kotlinx.coroutines.delay(delayMs)
      fetchCatalog(query, category, 0)
    }
  }

  /** The next page of the current search, unless one is on its way or there's no more. */
  fun moreCatalog() {
    val c = _catalog.value
    if (c.loading || !c.more) return
    _catalog.update { it.copy(loading = true) }
    catalogJob = viewModelScope.launch { fetchCatalog(c.query, c.category, c.entries.size) }
  }

  private suspend fun fetchCatalog(query: String, category: String, offset: Int) {
    try {
      val page: CatalogPage = repo.catalog(query, category, offset)
      _catalog.update { c ->
        val entries = if (offset == 0) page.entries else (c.entries + page.entries).distinctBy { it.name }
        c.copy(entries = entries, total = page.total, categories = page.categories, loading = false, error = null)
      }
    } catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    } catch (e: Exception) {
      _catalog.update { it.copy(loading = false, error = e.message ?: "Couldn't reach Hermes") }
    }
  }

  fun open(node: Learning.Node) {
    _detail.value = Loadable.Loading
    viewModelScope.launch {
      _detail.value = try {
        repo.detail(node.id)?.let { Loadable.Ready(it) } ?: Loadable.Failed("Hermes no longer has this.")
      } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      } catch (e: Exception) {
        Loadable.Failed(e.message ?: "Couldn't reach Hermes")
      }
    }
  }

  fun closeDetail() {
    _detail.value = null
  }

  private val _catalogReadme = MutableStateFlow<Pair<String, Loadable<CatalogReadme>>?>(null)

  /** The README of the catalog plugin whose page is open, by its name. */
  val catalogReadme: StateFlow<Pair<String, Loadable<CatalogReadme>>?> = _catalogReadme.asStateFlow()

  fun loadCatalogReadme(name: String) {
    if (_catalogReadme.value?.let { it.first == name && it.second !is Loadable.Failed } == true) return
    _catalogReadme.value = name to Loadable.Loading
    viewModelScope.launch {
      val r = try {
        Loadable.Ready(repo.catalogReadme(name))
      } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      } catch (e: Exception) {
        Loadable.Failed(e.message ?: "Couldn't reach Hermes")
      }
      if (_catalogReadme.value?.first == name) _catalogReadme.value = name to r
    }
  }

  private val _catalogInstall = MutableStateFlow<CatalogInstall>(CatalogInstall.Idle)
  val catalogInstall: StateFlow<CatalogInstall> = _catalogInstall.asStateFlow()

  /** Installs (or proposes) a catalog plugin; [catalogInstall] says how it goes. */
  fun installFromCatalog(name: String, request: InstallRequest) {
    if (_catalogInstall.value is CatalogInstall.Working) return
    val proposes = (_extensions.value as? Loadable.Ready)?.value?.installer?.proposes == true
    _catalogInstall.value = CatalogInstall.Working(name)
    viewModelScope.launch {
      val outcome = try {
        edits.install(request, proposes)
      } catch (e: kotlinx.coroutines.CancellationException) {
        _catalogInstall.value = CatalogInstall.Idle
        throw e
      }
      _catalogInstall.value = when (outcome) {
        is EditOutcome.Installed -> CatalogInstall.Done(name, outcome.message, outcome.url, outcome.proposed)
        EditOutcome.Done -> CatalogInstall.Done(name, "", null, false)
        EditOutcome.Cancelled -> CatalogInstall.Idle
        is EditOutcome.Stale -> CatalogInstall.Failed(name, outcome.message)
        is EditOutcome.Failed -> CatalogInstall.Failed(name, outcome.message)
      }
      if (_catalogInstall.value is CatalogInstall.Done) loadExtensions()
    }
  }

  /** Back to the catalog from a plugin's page or the page for how installing it went. */
  fun clearCatalogInstall() {
    if (_catalogInstall.value !is CatalogInstall.Working) _catalogInstall.value = CatalogInstall.Idle
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminScaffold(
  title: String,
  subtitle: String?,
  tag: String,
  onBack: () -> Unit,
  refreshing: Boolean,
  onRefresh: () -> Unit,
  snackbar: SnackbarHostState? = null,
  actions: @Composable RowScope.() -> Unit = {},
  content: @Composable () -> Unit,
) {
  val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
  Scaffold(
    modifier = Modifier.nestedScroll(scroll.nestedScrollConnection).testTag(tag),
    snackbarHost = { snackbar?.let { SnackbarHost(it) } },
    topBar = {
      LargeFlexibleTopAppBar(
        title = { Text(title) },
        subtitle = subtitle?.let { { Text(it) } },
        navigationIcon = {
          IconButton(onClick = onBack, modifier = Modifier.testTag("$tag-back")) { Icon(painterResource(R.drawable.ic_arrow_back), "Back") }
        },
        actions = actions,
        scrollBehavior = scroll,
      )
    },
  ) { padding ->
    PullToRefreshBox(
      refreshing,
      onRefresh,
      // The keyboard takes the bottom of the window: a field near the end of a page scrolls above it.
      Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
    ) { content() }
  }
}

@Composable
private fun <T> Loaded(state: Loadable<T>, onRetry: () -> Unit, content: @Composable (T) -> Unit) {
  when (state) {
    is Loadable.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.testTag("admin-loading")) }
    is Loadable.Failed -> Column(
      Modifier.fillMaxSize().padding(32.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Icon(painterResource(R.drawable.ic_cloud_off), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
      Text(state.message, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
      OutlinedButton(onClick = onRetry) { Text("Try again") }
    }
    is Loadable.Ready -> content(state.value)
  }
}

// ---------- Usage ----------

private val ranges = listOf(7 to "7 days", 30 to "30 days", 90 to "90 days")

@Composable
fun UsageRoute(onBack: () -> Unit, viewModel: AdminViewModel = hiltViewModel()) {
  var days by remember { mutableStateOf(30) }
  LaunchedEffect(days) { viewModel.loadUsage(days) }
  val state by viewModel.usage.collectAsStateWithLifecycle()
  UsageScreen(state, days, { days = it }, onBack, onRefresh = { viewModel.loadUsage(days) })
}

@Composable
fun UsageScreen(state: Loadable<HermesUsage>, days: Int, onDays: (Int) -> Unit, onBack: () -> Unit, onRefresh: () -> Unit = {}, today: java.time.LocalDate = java.time.LocalDate.now(), zone: java.time.ZoneId = java.time.ZoneId.systemDefault()) {
  AdminScaffold("Usage", "What Hermes spent, and on what", "usage", onBack, false, onRefresh) {
    Column {
      Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
      ) {
        ranges.forEachIndexed { i, (n, label) ->
          ToggleButton(
            checked = days == n,
            onCheckedChange = { onDays(n) },
            shapes = when (i) {
              0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
              ranges.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
              else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            },
            modifier = Modifier.weight(1f).testTag("usage-days-$n"),
          ) { Text(label) }
        }
      }
      Loaded(state, onRefresh) { usage ->
        val dashboard = remember(usage, today, zone) { usage.toDashboard(today, zone) }
        DashboardView(dashboard, today = today)
      }
    }
  }
}

// ---------- Memory & learning ----------

@Composable
fun LearningRoute(onBack: () -> Unit, onReview: () -> Unit, viewModel: AdminViewModel = hiltViewModel()) {
  LaunchedEffect(Unit) { viewModel.loadLearning() }
  val state by viewModel.learning.collectAsStateWithLifecycle()
  val detail by viewModel.detail.collectAsStateWithLifecycle()
  val busy by viewModel.busy.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }
  NoticeEffect(viewModel, snackbar)
  LearningScreen(state, onBack, viewModel::loadLearning, viewModel::open, onReview, snackbar = snackbar, busy = busy, onPauseCurator = viewModel::pauseCurator)
  detail?.let { d -> DetailSheet(d, busy, viewModel::closeDetail, viewModel::editMemory, viewModel::forgetMemory) }
}

@Composable
fun LearningScreen(
  state: Loadable<LearningState>,
  onBack: () -> Unit,
  onRefresh: () -> Unit,
  onOpen: (Learning.Node) -> Unit,
  onReview: () -> Unit,
  snackbar: SnackbarHostState? = null,
  busy: Boolean = false,
  onPauseCurator: (Boolean) -> Unit = {},
) {
  val subtitle = (state as? Loadable.Ready)?.value?.learning?.let { l ->
    val skills = l.nodes.count { !it.memory }
    val memories = l.nodes.size - skills
    "${plural(skills, "skill")} · ${plural(memories, "memory", "memories")}"
  }
  AdminScaffold("Memory & learning", subtitle, "learning", onBack, false, onRefresh, snackbar) {
    Loaded(state, onRefresh) { s ->
      LazyColumn(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
          Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
              Text("Constellation", style = MaterialTheme.typography.titleMedium)
              if (s.learning.nodes.isEmpty()) {
                Text("Nothing learned yet. Skills Hermes makes or uses, and what it remembers, show here.", color = MaterialTheme.colorScheme.onSurfaceVariant)
              } else {
                Constellation(s.learning, onOpen)
              }
            }
          }
        }
        s.status?.let { st -> item { StoredMemory(st, onReview) } }
        s.status?.curator?.let { c -> item { CuratorCard(c, busy, onPauseCurator) } }
        nodeList("Skills", s.learning.nodes.filter { !it.memory }.sortedByDescending { it.uses }, onOpen)
        nodeList("Memories", s.learning.nodes.filter { it.memory }, onOpen)
      }
    }
  }
}

private fun LazyListScope.nodeList(title: String, nodes: List<Learning.Node>, onOpen: (Learning.Node) -> Unit) {
  if (nodes.isEmpty()) return
  item { Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 4.dp, top = 8.dp)) }
  items(nodes, key = { it.id }) { n ->
    val i = nodes.indexOf(n)
    SegmentedListItem(
      onClick = { onOpen(n) },
      shapes = ListItemDefaults.segmentedShapes(index = i, count = nodes.size),
      leadingContent = { Icon(painterResource(if (n.memory) R.drawable.ic_lightbulb else R.drawable.ic_bolt), null) },
      supportingContent = {
        val bits = if (n.memory) listOfNotNull(if (n.source == "user") "About you" else "Agent memory")
        else listOfNotNull(n.category.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() }, plural(n.uses, "use"), "Pinned".takeIf { n.pinned })
        Text(bits.joinToString(" · "))
      },
      modifier = Modifier.testTag("learning-node-${n.id}"),
    ) { Text(n.label, maxLines = 2, overflow = TextOverflow.Ellipsis) }
  }
}

/**
 * Skills and memories as stars: skills on an outer ring by category, memories on an inner one,
 * lines where Hermes links them. A tap opens the nearest star; the lists below say the same for
 * anyone not using the picture.
 */
@Composable
private fun Constellation(learning: Learning, onOpen: (Learning.Node) -> Unit) {
  val nodes = remember(learning) { learning.nodes.take(MAX_STARS) }
  val positions = remember(nodes) { layout(nodes) }
  val index = remember(nodes) { nodes.withIndex().associate { (i, n) -> n.id to i } }
  val colors = MaterialTheme.colorScheme
  val measurer = androidx.compose.ui.text.rememberTextMeasurer()
  val labelStyle = MaterialTheme.typography.labelSmall.copy(color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
  Canvas(
    Modifier.fillMaxWidth().aspectRatio(1f)
      .semantics { contentDescription = "${nodes.size} things Hermes learned, linked. They're listed below." }
      .pointerInput(nodes) {
        detectTapGestures { tap ->
          val near = positions.withIndex().minByOrNull { (_, p) -> hypot(p.x * size.width - tap.x, p.y * size.height - tap.y) }
          if (near != null && hypot(near.value.x * size.width - tap.x, near.value.y * size.height - tap.y) < 32.dp.toPx()) onOpen(nodes[near.index])
        }
      }
      .testTag("learning-constellation"),
  ) {
    learning.edges.forEach { (a, b) ->
      val i = index[a] ?: return@forEach
      val j = index[b] ?: return@forEach
      drawLine(colors.outlineVariant, Offset(positions[i].x * size.width, positions[i].y * size.height), Offset(positions[j].x * size.width, positions[j].y * size.height), strokeWidth = 1.5.dp.toPx())
    }
    nodes.forEachIndexed { i, n ->
      val c = Offset(positions[i].x * size.width, positions[i].y * size.height)
      val r = (if (n.memory) 5.dp else (6 + sqrt(n.uses.toFloat()).coerceAtMost(6f)).dp).toPx()
      val tint: Color = if (n.memory) colors.tertiary else colors.primary
      drawCircle(tint.copy(alpha = 0.18f), r * 2.2f, c)
      drawCircle(tint, r, c)
      // Names under the stars while there's room for them; a crowded sky leaves them to the lists.
      if (nodes.size <= MAX_LABELLED) {
        val width = 92.dp.toPx().toInt()
        // A name breaks after its hyphens, underscores and slashes, not in the middle of a word.
        val text = measurer.measure(
          n.label.replace(Regex("([-_/])"), "$1\u200B"), labelStyle, overflow = TextOverflow.Ellipsis, maxLines = 2,
          constraints = androidx.compose.ui.unit.Constraints(maxWidth = width),
        )
        val x = (c.x - text.size.width / 2f).coerceIn(0f, size.width - text.size.width)
        val y = (c.y + r * 2.2f + 2.dp.toPx()).coerceAtMost(size.height - text.size.height)
        drawText(text, topLeft = Offset(x, y))
      }
    }
  }
}

private const val MAX_STARS = 120
private const val MAX_LABELLED = 30

private data class Point(val x: Float, val y: Float)

/** Where each star goes, as fractions of the square: deterministic, so the sky stays put between loads. */
private fun layout(nodes: List<Learning.Node>): List<Point> {
  val skills = nodes.withIndex().filter { !it.value.memory }.sortedWith(compareBy({ it.value.category }, { it.value.id }))
  val memories = nodes.withIndex().filter { it.value.memory }
  val out = MutableList(nodes.size) { Point(0.5f, 0.5f) }
  fun ring(items: List<IndexedValue<Learning.Node>>, radius: Float, turn: Float) {
    items.forEachIndexed { k, (i, _) ->
      val a = 2 * PI * k / items.size.coerceAtLeast(1) + turn
      // Every other star a little in or out, so a full ring doesn't read as a circle.
      val r = radius + if (k % 2 == 0) 0.03f else -0.03f
      out[i] = Point((0.5 + r * cos(a)).toFloat(), (0.5 + r * sin(a)).toFloat())
    }
  }
  ring(skills, if (memories.isEmpty()) 0.34f else 0.37f, -PI.toFloat() / 2)
  ring(memories, if (skills.isEmpty()) 0.36f else 0.20f, -PI.toFloat() / 2 + PI.toFloat() / memories.size.coerceAtLeast(1))
  return spread(out, nodes.size <= MAX_LABELLED)
}

/**
 * Moves stars apart until no two of their boxes (the star with its label under it, while labels
 * show) overlap, each step along the axis that overlaps least; the same input always settles the
 * same way.
 */
private fun spread(start: List<Point>, labelled: Boolean): List<Point> {
  val p = start.map { floatArrayOf(it.x, it.y) }
  // Half the box's width, and how far it reaches above and below the star, as fractions of the sky.
  val half = if (labelled) 0.13f else 0.03f
  val up = 0.035f
  val down = if (labelled) 0.13f else 0.035f
  repeat(200) {
    var moved = false
    for (i in p.indices) for (j in i + 1 until p.size) {
      val ox = 2 * half - kotlin.math.abs(p[j][0] - p[i][0])
      // j below i: i's label against j's top; j above: the other way round.
      val below = p[j][1] >= p[i][1]
      val oy = (up + down) - kotlin.math.abs(p[j][1] - p[i][1])
      if (ox <= 0f || oy <= 0f) continue
      moved = true
      if (ox < oy) {
        val d = ox / 2 + 0.002f
        val sign = if (p[j][0] >= p[i][0]) 1f else -1f
        p[i][0] -= sign * d; p[j][0] += sign * d
      } else {
        val d = oy / 2 + 0.002f
        val sign = if (below) 1f else -1f
        p[i][1] -= sign * d; p[j][1] += sign * d
      }
    }
    p.forEach { it[0] = it[0].coerceIn(half, 1 - half); it[1] = it[1].coerceIn(up + 0.02f, 1 - down) }
    if (!moved) return p.map { Point(it[0], it[1]) }
  }
  return p.map { Point(it[0], it[1]) }
}

@Composable
private fun StoredMemory(s: MemoryStatus, onReview: () -> Unit) {
  Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text("Stored memory", style = MaterialTheme.typography.titleMedium)
      KeyValue("Agent memory", bytes(s.memoryBytes))
      KeyValue("About you", bytes(s.userBytes))
      if (s.provider.isNotBlank()) KeyValue("Memory provider", s.provider)
      OutlinedButton(onClick = onReview, modifier = Modifier.testTag("learning-review")) { Text("Review what Hermes asked to remember") }
    }
  }
}

@Composable
private fun CuratorCard(c: MemoryStatus.Curator, busy: Boolean, onPause: (Boolean) -> Unit) {
  Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text("Skill curator", style = MaterialTheme.typography.titleMedium)
      KeyValue("State", when {
        !c.enabled -> "Off"
        c.paused -> "Paused"
        else -> "On"
      })
      c.intervalHours?.let { KeyValue("Runs every", if (it % 24 == 0) plural(it / 24, "day") else plural(it, "hour")) }
      KeyValue("Last run", c.lastRunAt?.let(::lastRun) ?: "Never")
      Text("Hermes reviews and tidies the skills it learned, in the background.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      if (c.enabled) {
        OutlinedButton(onClick = { onPause(!c.paused) }, enabled = !busy, modifier = Modifier.testTag("curator-pause")) {
          Icon(painterResource(if (c.paused) R.drawable.ic_play_arrow else R.drawable.ic_pause), null, Modifier.size(ButtonDefaults.IconSize))
          Spacer(Modifier.width(ButtonDefaults.IconSpacing))
          Text(if (c.paused) "Resume" else "Pause")
        }
      }
    }
  }
}

@Composable
private fun KeyValue(key: String, value: String) {
  Row(Modifier.fillMaxWidth()) {
    Text(key, Modifier.weight(1f))
    Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailSheet(
  state: Loadable<LearnedDetail>,
  busy: Boolean,
  onDismiss: () -> Unit,
  onEdit: (LearnedDetail, String) -> Unit,
  onForget: (LearnedDetail) -> Unit,
) {
  ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.testTag("learning-detail")) {
    Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      when (state) {
        is Loadable.Loading -> LoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
        is Loadable.Failed -> Text(state.message)
        is Loadable.Ready -> LearnedText(state.value, busy, onEdit, onForget)
      }
    }
  }
}

@Composable
private fun LearnedText(d: LearnedDetail, busy: Boolean, onEdit: (LearnedDetail, String) -> Unit, onForget: (LearnedDetail) -> Unit) {
  var draft by rememberSaveable(d.id) { mutableStateOf<String?>(null) }
  Text(if (d.memory) "Memory" else "Skill", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
  val editing = draft
  if (editing != null) {
    OutlinedTextField(
      value = editing,
      onValueChange = { draft = it },
      enabled = !busy,
      modifier = Modifier.fillMaxWidth().testTag("memory-edit-text"),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Button(onClick = { onEdit(d, editing.trim()) }, enabled = !busy && editing.isNotBlank() && editing.trim() != d.content.trim(), modifier = Modifier.testTag("memory-save")) { Text("Save") }
      TextButton(onClick = { draft = null }, enabled = !busy) { Text("Cancel") }
    }
    return
  }
  Text(
    d.content.ifBlank { "Empty." },
    style = if (d.memory) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
  )
  if (d.memory) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(onClick = { draft = d.content }, enabled = !busy, modifier = Modifier.testTag("memory-edit")) {
        Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text("Edit")
      }
      OutlinedButton(onClick = { onForget(d) }, enabled = !busy, modifier = Modifier.testTag("memory-forget")) {
        Icon(painterResource(R.drawable.ic_delete), null, Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text("Forget")
      }
    }
  } else {
    Text("Skills come from your Hermes config, so change them there.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

// ---------- Soul ----------

@Composable
fun SoulRoute(onBack: () -> Unit, viewModel: AdminViewModel = hiltViewModel()) {
  LaunchedEffect(Unit) { viewModel.loadSoul() }
  val state by viewModel.soul.collectAsStateWithLifecycle()
  val busy by viewModel.busy.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }
  NoticeEffect(viewModel, snackbar)
  SoulScreen(state, onBack, viewModel::loadSoul, snackbar, busy, viewModel::saveSoul)
}

@Composable
fun SoulScreen(
  state: Loadable<Soul>,
  onBack: () -> Unit,
  onRefresh: () -> Unit = {},
  snackbar: SnackbarHostState? = null,
  busy: Boolean = false,
  onSave: (Soul, String, () -> Unit) -> Unit = { _, _, _ -> },
  startEditing: Boolean = false,
) {
  val soul = (state as? Loadable.Ready)?.value
  var draft by rememberSaveable { mutableStateOf(if (startEditing) soul?.text else null) }
  val editing = draft
  BackHandler(enabled = editing != null && !busy) { draft = null }
  AdminScaffold(
    "Soul",
    "Hermes' personality and standing instructions",
    "soul",
    onBack,
    false,
    onRefresh,
    snackbar,
    actions = {
      if (editing != null && soul != null) {
        TextButton(onClick = { draft = null }, enabled = !busy) { Text("Cancel") }
        Button(
          onClick = { onSave(soul, editing) { draft = null } },
          enabled = !busy && editing != soul.text,
          modifier = Modifier.padding(end = 8.dp).testTag("soul-save"),
        ) { Text("Save") }
      } else if (soul?.editable == true) {
        FilledTonalButton(onClick = { draft = soul.text }, modifier = Modifier.padding(end = 8.dp).testTag("soul-edit")) {
          Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(ButtonDefaults.IconSize))
          Spacer(Modifier.width(ButtonDefaults.IconSpacing))
          Text("Edit")
        }
      }
    },
  ) {
    Loaded(state, onRefresh) { s ->
      Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        if (editing != null) {
          OutlinedTextField(
            value = editing,
            onValueChange = { draft = it },
            enabled = !busy,
            supportingText = { Text("Saving asks for biometrics. New threads use the new soul.") },
            modifier = Modifier.fillMaxWidth().testTag("soul-edit-text"),
          )
        } else {
          Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            Text(
              s.text.ifBlank { "Hermes has no soul file, so it uses its built-in personality." },
              style = MaterialTheme.typography.bodyLarge,
              color = if (s.text.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
              modifier = Modifier.padding(20.dp).testTag("soul-text"),
            )
          }
          if (s.truncated) {
            Text(
              "This soul is too long to show whole here, so it can't be edited from the phone.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(16.dp),
            )
          }
        }
      }
    }
  }
}

// ---------- Plugins & MCP ----------

/** Shows each notice in [snackbar], with "Open" for a proposal's link. */
@Composable
internal fun NoticeEffect(viewModel: AdminViewModel, snackbar: SnackbarHostState) {
  val uri = LocalUriHandler.current
  LaunchedEffect(Unit) {
    viewModel.notice.collect { n ->
      // An error as a provider wrote it, said plainly, with the link it names.
      val plain = io.github.rashkash103.hermes.data.FriendlyError.of(n.text).takeIf { io.github.rashkash103.hermes.data.FriendlyError.isRaw(n.text) }
      val url = n.url ?: plain?.link?.url
      val label = if (n.url != null) "Open" else plain?.link?.label
      val result = snackbar.showSnackbar(plain?.summary ?: n.text, actionLabel = label, withDismissAction = url != null)
      if (result == SnackbarResult.ActionPerformed) url?.let { runCatching { uri.openUri(it) } }
    }
  }
}

@Composable
fun ExtensionsRoute(onBack: () -> Unit, onBrowse: () -> Unit = {}, viewModel: AdminViewModel = hiltViewModel()) {
  LaunchedEffect(Unit) { viewModel.loadExtensions() }
  val state by viewModel.extensions.collectAsStateWithLifecycle()
  val busy by viewModel.busy.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }
  NoticeEffect(viewModel, snackbar)
  val keys by viewModel.pluginKeys.collectAsStateWithLifecycle()
  val signIn by viewModel.signIn.collectAsStateWithLifecycle()
  ExtensionsScreen(
    state, onBack, viewModel::loadExtensions, snackbar = snackbar, busy = busy, onInstall = viewModel::install, onBrowse = onBrowse,
    pluginKeys = keys, onLoadKeys = viewModel::loadPluginKeys, onSignIn = viewModel::signIn,
  )
  signIn?.let { SignInSheet(it, onRetry = { viewModel.signIn(it.name) }, onPaste = viewModel::pasteRedirect, onDismiss = viewModel::cancelSignIn) }
}

/** Which row's sheet is open: a server or a plugin, by name. */
private sealed interface Picked {
  data class Server(val name: String) : Picked

  data class Plugin(val key: String) : Picked

  /** The Keys sheet of a user plugin, by name. */
  data class Keys(val name: String) : Picked
}

/** The app talks to Hermes through this plugin, so it isn't switched off or removed from here. */
private const val OWN_PLUGIN = "hermes-android"

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ExtensionsScreen(
  state: Loadable<ExtensionsState>,
  onBack: () -> Unit,
  onRefresh: () -> Unit = {},
  snackbar: SnackbarHostState? = null,
  busy: Boolean = false,
  startAdding: Boolean = false,
  onInstall: (InstallRequest, () -> Unit) -> Unit = { _, _ -> },
  onBrowse: () -> Unit = {},
  pluginKeys: Loadable<List<PluginKey>>? = null,
  onLoadKeys: (String?) -> Unit = {},
  startPicked: String? = null,
  onSignIn: (String) -> Unit = {},
) {
  val ready = (state as? Loadable.Ready)?.value
  val subtitle = ready?.let { s -> "${s.plugins.count { it.enabled }} of ${s.plugins.size} plugins on · ${plural(s.servers.size, "MCP server")}" }
  var adding by rememberSaveable { mutableStateOf(startAdding) }
  var picked by remember { mutableStateOf<Picked?>(startPicked?.let { Picked.Keys(it) }) }
  var query by rememberSaveable { mutableStateOf("") }
  AdminScaffold(
    "Plugins & MCP", subtitle, "extensions", onBack, false, onRefresh, snackbar,
    actions = {
      if (ready?.canChange == true) {
        FilledTonalButton(onClick = { adding = true }, enabled = !busy, modifier = Modifier.padding(end = 8.dp).testTag("extensions-add")) {
          Icon(painterResource(R.drawable.ic_add), null, Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text("Add")
        }
      }
    },
  ) {
    Loaded(state, onRefresh) { s ->
      LazyColumn(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        installerNote(s)?.let { note ->
          item {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
              Text(note, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp).testTag("installer-note"))
            }
          }
        }
        item {
          SegmentedListItem(
            onClick = onBrowse,
            shapes = ListItemDefaults.segmentedShapes(index = 0, count = 1),
            leadingContent = { Icon(painterResource(R.drawable.ic_storefront), null) },
            supportingContent = { Text("Thousands of plugins, MCP servers among them, each pinned to a fixed version.") },
            trailingContent = { Icon(painterResource(R.drawable.ic_chevron_right), null) },
            modifier = Modifier.padding(bottom = 8.dp).testTag("extensions-browse"),
          ) { Text("Browse Hermes' plugin catalog") }
        }
        if (s.servers.size + s.plugins.size > 5) {
          item(key = "search") {
            OutlinedTextField(
              value = query,
              onValueChange = { query = it },
              singleLine = true,
              placeholder = { Text("Search what's installed") },
              leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
              trailingIcon = if (query.isNotEmpty()) {
                { IconButton(onClick = { query = "" }) { Icon(painterResource(R.drawable.ic_close), "Clear") } }
              } else {
                null
              },
              shape = MaterialTheme.shapes.extraLarge,
              modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("extensions-search"),
            )
          }
        }
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        fun hit(vararg text: String?) = words.all { w -> text.any { it?.lowercase()?.contains(w) == true } }
        val servers = s.servers.filter { hit(it.name, it.transport, it.target) }
        val plugins = s.plugins.filter { hit(it.name, it.key, it.description, it.source) }
        if (words.isNotEmpty() && servers.isEmpty() && plugins.isEmpty()) {
          item(key = "none") {
            Text("Nothing installed matches.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(4.dp).testTag("extensions-no-match"))
          }
        }
        if (words.isEmpty() || servers.isNotEmpty()) item(key = "mcp-header") { Header("MCP servers") }
        if (s.servers.isEmpty()) {
          item { Text("No MCP servers.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(4.dp)) }
        }
        itemsIndexed(servers, key = { _, m -> "mcp-" + m.name }) { i, m ->
          SegmentedListItem(
            onClick = { picked = Picked.Server(m.name) },
            // An OAuth server opens to sign in, which needs no installer.
            enabled = s.canChange || m.oauth,
            shapes = ListItemDefaults.segmentedShapes(index = i, count = servers.size),
            leadingContent = { Icon(painterResource(R.drawable.ic_cable), null) },
            supportingContent = {
              Text(listOfNotNull(m.transport.uppercase(), m.tools?.let { plural(it, "tool") }, m.target).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            trailingContent = { StatusText(mcpStatus(m), m.enabled && !m.needsAuth && !(m.oauth && !m.signedIn) && m.status != "error") },
            modifier = Modifier.testTag("mcp-${m.name}"),
          ) { Text(m.name) }
        }
        if (words.isEmpty() || plugins.isNotEmpty()) item(key = "plugins-header") { Header("Plugins") }
        itemsIndexed(plugins, key = { _, p -> "plugin-" + p.key }) { i, p ->
          SegmentedListItem(
            onClick = { picked = Picked.Plugin(p.key) },
            enabled = s.canChange,
            shapes = ListItemDefaults.segmentedShapes(index = i, count = plugins.size),
            supportingContent = {
              Column {
                Text(p.description, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(p.version, p.source.takeIf { it.isNotBlank() }).joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
              }
            },
            trailingContent = { StatusText(if (p.enabled) "On" else p.status.replace('_', ' ').replaceFirstChar { it.uppercase() }.ifBlank { "Off" }, p.enabled) },
            modifier = Modifier.testTag("plugin-${p.key}"),
          ) { Text(p.name) }
        }
      }
    }
  }
  val s = ready ?: return
  if (adding) AddSheet(s.installer?.proposes == true, s.installer?.keys == true, busy, onDismiss = { adding = false }) { r -> onInstall(r) { adding = false } }
  when (val p = picked) {
    is Picked.Server -> s.servers.firstOrNull { it.name == p.name }?.let { m ->
      ItemSheet(
        title = m.name,
        detail = listOfNotNull(m.transport.uppercase(), m.target).joinToString(" · "),
        on = m.enabled,
        canToggle = s.canChange && s.installer?.mcpToggle == true,
        canRemove = s.canChange,
        busy = busy,
        note = if (m.oauth) (if (m.signedIn) "Hermes is signed in. Sign in again to use another account." else "Hermes needs you to sign in to use it.") else null,
        onDismiss = { picked = null },
        onSignIn = if (m.oauth) {
          {
            picked = null
            onSignIn(m.name)
          }
        } else {
          null
        },
        signedIn = m.signedIn,
      ) { action -> onInstall(InstallRequest(InstallRequest.Kind.MCP, action, m.name)) { picked = null } }
    } ?: run { picked = null }
    is Picked.Plugin -> s.plugins.firstOrNull { it.key == p.key }?.let { pl ->
      val own = pl.name == OWN_PLUGIN
      ItemSheet(
        title = pl.name,
        detail = pl.description,
        on = pl.enabled,
        canToggle = !own,
        canRemove = !own && pl.source != "bundled",
        note = if (own) "The app talks to Hermes through this plugin, so it stays on." else null,
        busy = busy,
        onDismiss = { picked = null },
        // A user plugin's keys, when the bridge can carry them.
        onKeys = if (!own && pl.source != "bundled" && s.installer?.keys == true) {
          {
            picked = Picked.Keys(pl.name)
            onLoadKeys(pl.name)
          }
        } else {
          null
        },
      ) { action ->
        // Switching names the plugin by its key; removing names its folder (only user installs).
        val target = if (action == InstallRequest.Action.REMOVE) pl.name else pl.key
        onInstall(InstallRequest(InstallRequest.Kind.PLUGIN, action, target)) { picked = null }
      }
    } ?: run { picked = null }
    is Picked.Keys -> KeysSheet(
      name = p.name,
      state = pluginKeys,
      proposes = s.installer?.proposes == true,
      busy = busy,
      onDismiss = {
        picked = null
        onLoadKeys(null)
      },
    ) { r ->
      onInstall(r) {
        picked = null
        onLoadKeys(null)
      }
    }
    null -> Unit
  }
}

// ---------- Plugin catalog ----------

@Composable
fun CatalogRoute(onBack: () -> Unit, viewModel: AdminViewModel = hiltViewModel()) {
  LaunchedEffect(Unit) {
    viewModel.loadExtensions()
    if (viewModel.catalog.value.entries.isEmpty()) viewModel.searchCatalog()
  }
  val state by viewModel.catalog.collectAsStateWithLifecycle()
  val extensions by viewModel.extensions.collectAsStateWithLifecycle()
  val install by viewModel.catalogInstall.collectAsStateWithLifecycle()
  val readme by viewModel.catalogReadme.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }
  NoticeEffect(viewModel, snackbar)
  CatalogScreen(
    state, (extensions as? Loadable.Ready)?.value, onBack,
    onSearch = { q, c -> viewModel.searchCatalog(q, c, if (c == state.category) 300 else 0) },
    onMore = viewModel::moreCatalog,
    snackbar = snackbar,
    install = install,
    readme = readme,
    onLoadReadme = viewModel::loadCatalogReadme,
    onInstall = viewModel::installFromCatalog,
    onClosePlugin = viewModel::clearCatalogInstall,
  )
}

/** Hermes' curated plugins: search them, filter by category, and install one pinned to the catalog's commit. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CatalogScreen(
  state: CatalogState,
  extensions: ExtensionsState?,
  onBack: () -> Unit,
  onSearch: (String, String) -> Unit = { _, _ -> },
  onMore: () -> Unit = {},
  snackbar: SnackbarHostState? = null,
  install: CatalogInstall = CatalogInstall.Idle,
  readme: Pair<String, Loadable<CatalogReadme>>? = null,
  onLoadReadme: (String) -> Unit = {},
  onInstall: (String, InstallRequest) -> Unit = { _, _ -> },
  onClosePlugin: () -> Unit = {},
  opened: CatalogPlugin? = null,
) {
  var picked by remember { mutableStateOf(opened) }
  val installed = extensions?.plugins.orEmpty().map { it.name }.toSet()
  val list = rememberLazyListState()
  val focus = LocalFocusManager.current
  val close = {
    picked = null
    onClosePlugin()
  }
  val motion = MaterialTheme.motionScheme
  androidx.compose.animation.AnimatedContent(
    targetState = picked?.let { it to ((install as? CatalogInstall.Done)?.takeIf { d -> d.name == it.name }) },
    transitionSpec = {
      val forward = initialState == null || (initialState?.second == null && targetState?.second != null)
      (androidx.compose.animation.fadeIn(motion.defaultEffectsSpec()) +
        androidx.compose.animation.slideInHorizontally(motion.defaultSpatialSpec()) { if (forward) it / 4 else -it / 4 }) togetherWith
        (androidx.compose.animation.fadeOut(motion.fastEffectsSpec()) +
          androidx.compose.animation.slideOutHorizontally(motion.defaultSpatialSpec()) { if (forward) -it / 4 else it / 4 })
    },
    contentKey = { it?.let { (p, d) -> p.name + (if (d != null) "/done" else "") } },
    label = "catalog",
  ) { shown ->
    if (shown == null) {
      CatalogList(state, installed, list, onBack, onSearch, onMore, snackbar) { e ->
        focus.clearFocus()
        picked = e
      }
    } else {
      val (e, done) = shown
      androidx.activity.compose.BackHandler(onBack = close)
      if (done != null) {
        CatalogDonePage(e, done, onBack = close)
      } else {
        CatalogPluginPage(
          e,
          installed = e.name in installed,
          canInstall = extensions?.canChange == true,
          proposes = extensions?.installer?.proposes == true,
          keys = extensions?.installer?.keys == true,
          working = (install as? CatalogInstall.Working)?.name == e.name,
          failure = (install as? CatalogInstall.Failed)?.takeIf { it.name == e.name }?.message,
          readme = readme?.takeIf { it.first == e.name }?.second,
          onBack = close,
          onLoadReadme = { onLoadReadme(e.name) },
          onInstall = { r -> onInstall(e.name, r) },
        )
      }
    }
  }
}

/** The catalog's search, categories and results; [onPick] opens one's page. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CatalogList(
  state: CatalogState,
  installed: Set<String>,
  list: androidx.compose.foundation.lazy.LazyListState,
  onBack: () -> Unit,
  onSearch: (String, String) -> Unit,
  onMore: () -> Unit,
  snackbar: SnackbarHostState?,
  onPick: (CatalogPlugin) -> Unit,
) {
  // Near the end of what's loaded: ask for the next page.
  LaunchedEffect(list, state.entries.size, state.more) {
    snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
      .collect { last -> if (state.more && last >= list.layoutInfo.totalItemsCount - 4) onMore() }
  }
  val subtitle = if (state.loading && state.entries.isEmpty()) null else plural(state.total, "plugin")
  AdminScaffold("Plugin catalog", subtitle, "catalog", onBack, false, { onSearch(state.query, state.category) }, snackbar) {
    Column(Modifier.fillMaxSize()) {
      OutlinedTextField(
        value = state.query,
        onValueChange = { onSearch(it, state.category) },
        singleLine = true,
        placeholder = { Text("Search plugins") },
        leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
        trailingIcon = if (state.query.isNotEmpty()) {
          { IconButton(onClick = { onSearch("", state.category) }) { Icon(painterResource(R.drawable.ic_close), "Clear") } }
        } else {
          null
        },
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("catalog-search"),
      )
      val categories = state.categories.entries.sortedByDescending { it.value }
      LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
          FilterChip(selected = state.category.isEmpty(), onClick = { onSearch(state.query, "") }, label = { Text("All") })
        }
        items(categories, key = { it.key }) { (name, count) ->
          FilterChip(
            selected = state.category == name,
            onClick = { onSearch(state.query, if (state.category == name) "" else name) },
            label = { Text("${name.replaceFirstChar { it.uppercase() }} $count") },
            modifier = Modifier.testTag("catalog-category-$name"),
          )
        }
      }
      when {
        state.error != null && state.entries.isEmpty() -> Loaded(Loadable.Failed(state.error), { onSearch(state.query, state.category) }) {}
        state.loading && state.entries.isEmpty() -> Loaded(Loadable.Loading, {}) {}
        else -> LazyColumn(state = list, contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          if (state.entries.isEmpty()) {
            item { Text("No plugins match.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(4.dp)) }
          }
          itemsIndexed(state.entries, key = { _, e -> e.name }) { i, e ->
            SegmentedListItem(
              onClick = { onPick(e) },
              shapes = ListItemDefaults.segmentedShapes(index = i, count = state.entries.size),
              leadingContent = { TierIcon(e) },
              supportingContent = {
                Column {
                  Text(e.description, maxLines = 2, overflow = TextOverflow.Ellipsis)
                  Text(
                    listOf(e.maintainer, e.version, e.category).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              },
              trailingContent = if (e.name in installed) {
                { StatusText("Installed", true) }
              } else {
                null
              },
              modifier = Modifier.testTag("catalog-${e.name}"),
            ) { Text(e.displayName) }
          }
          if (state.loading && state.entries.isNotEmpty()) {
            item { Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { LoadingIndicator() } }
          }
        }
      }
    }
  }
}

@Composable
internal fun TierIcon(e: CatalogPlugin) {
  if (e.reviewed) {
    Icon(painterResource(R.drawable.ic_verified), e.tier.replaceFirstChar { it.uppercase() }, tint = MaterialTheme.colorScheme.primary)
  } else {
    Icon(painterResource(R.drawable.ic_extension), null)
  }
}

private fun installerNote(s: ExtensionsState): String? = when {
  s.installer == null -> null
  !s.canChange -> "Update the bridge to add or remove these from the phone."
  s.installer.proposes -> "Changes here are proposed for review, and reach Hermes once they're accepted."
  else -> null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ItemSheet(
  title: String,
  detail: String,
  on: Boolean,
  canToggle: Boolean,
  canRemove: Boolean,
  busy: Boolean,
  note: String? = null,
  onDismiss: () -> Unit,
  onKeys: (() -> Unit)? = null,
  onSignIn: (() -> Unit)? = null,
  signedIn: Boolean = false,
  onAction: (InstallRequest.Action) -> Unit,
) {
  ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.testTag("extension-sheet")) {
    Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Text(title, style = MaterialTheme.typography.headlineSmall)
      if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      note?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (onSignIn != null) {
          val label = if (signedIn) "Sign in again" else "Sign in"
          if (signedIn) {
            OutlinedButton(onClick = onSignIn, enabled = !busy, modifier = Modifier.testTag("extension-sign-in")) { Text(label) }
          } else {
            Button(onClick = onSignIn, enabled = !busy, modifier = Modifier.testTag("extension-sign-in")) { Text(label) }
          }
        }
        if (onKeys != null) {
          OutlinedButton(onClick = onKeys, enabled = !busy, modifier = Modifier.testTag("extension-keys")) {
            Icon(painterResource(R.drawable.ic_key), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Keys")
          }
        }
        if (canToggle) {
          OutlinedButton(
            onClick = { onAction(if (on) InstallRequest.Action.DISABLE else InstallRequest.Action.ENABLE) },
            enabled = !busy,
            modifier = Modifier.testTag("extension-toggle"),
          ) { Text(if (on) "Turn off" else "Turn on") }
        }
        if (canRemove) {
          Button(
            onClick = { onAction(InstallRequest.Action.REMOVE) },
            enabled = !busy,
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
            modifier = Modifier.testTag("extension-remove"),
          ) {
            Icon(painterResource(R.drawable.ic_delete), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Remove")
          }
        }
      }
      if (busy) LoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun KeysSheet(
  name: String,
  state: Loadable<List<PluginKey>>?,
  proposes: Boolean,
  busy: Boolean,
  onDismiss: () -> Unit,
  onSave: (InstallRequest) -> Unit,
) {
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), modifier = Modifier.testTag("keys-sheet")) {
    KeysForm(name, state, proposes, busy, onSave)
  }
}

/** Plugin [name]'s keys: one field each, blank to leave it as it is. Values never come back from Hermes. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun KeysForm(name: String, state: Loadable<List<PluginKey>>?, proposes: Boolean, busy: Boolean, onSave: (InstallRequest) -> Unit) {
  val uri = LocalUriHandler.current
  // Not saved across recreation: a key shouldn't sit in saved state.
  val values = remember(name) { mutableStateMapOf<String, String>() }
  Column(
    Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp).verticalScroll(rememberScrollState()),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Text("$name's keys", style = MaterialTheme.typography.headlineSmall)
    when (state) {
      null, Loadable.Loading -> LoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
      is Loadable.Failed -> io.github.rashkash103.hermes.ui.components.ErrorNote(state.message)
      is Loadable.Ready -> {
        val keys = state.value
        if (keys.isEmpty()) Text("It doesn't ask for any keys.", style = MaterialTheme.typography.bodyMedium)
        keys.forEach { k ->
          if (k.refused != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("keys-refused-${k.name}")) {
              Icon(painterResource(R.drawable.ic_info), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
              Text("${k.name}: Hermes reads it itself, so set it on Hermes' side.", style = MaterialTheme.typography.bodyMedium)
            }
          } else {
            KeyField(k.name, values[k.name].orEmpty(), { values[k.name] = it }, busy, optional = !k.required, set = k.set, description = k.description)
            if (k.url.isNotBlank()) {
              TextButton(onClick = { runCatching { uri.openUri(k.url) } }) { Text("Get ${k.name}") }
            }
          }
        }
        val request = InstallRequest.pluginKeys(name, values.toMap())
        if (keys.any { it.refused == null }) {
          val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
          Button(onClick = { keyboard?.hide(); request?.let(onSave) }, enabled = !busy && request != null, modifier = Modifier.fillMaxWidth().testTag("keys-save")) {
            Text(if (proposes) "Propose" else "Save")
          }
          Text(
            (if (proposes) "The bridge encrypts each key before proposing it, so only Hermes' deployment can read it." else "Hermes keeps them in its own settings.") +
              (if (proposes) " Proposing" else " Saving") + " asks for biometrics.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }
    if (busy) LoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
  }
}

/** One key's field, hidden as it's typed. [set] says Hermes has a value already. */
@Composable
internal fun KeyField(name: String, value: String, onChange: (String) -> Unit, busy: Boolean, optional: Boolean, set: Boolean, description: String = "") {
  OutlinedTextField(
    value = value, onValueChange = onChange, singleLine = true, enabled = !busy,
    label = { Text(if (optional) "$name (optional)" else name) },
    placeholder = if (set) ({ Text("Set; leave blank to keep it") }) else null,
    supportingText = {
      Text(listOfNotNull(description.takeIf { it.isNotBlank() }, if (set) "Set" else "Not set").joinToString(" · "))
    },
    visualTransformation = PasswordVisualTransformation(),
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
    modifier = Modifier.fillMaxWidth().testTag("key-$name"),
  )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AddSheet(proposes: Boolean, keys: Boolean, busy: Boolean, onDismiss: () -> Unit, onAdd: (InstallRequest) -> Unit) {
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), modifier = Modifier.testTag("extension-add-sheet")) {
    AddForm(proposes, busy, keys = keys, onAdd = onAdd)
  }
}

/** What to add: an MCP server by URL or command, or a plugin from git. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AddForm(proposes: Boolean, busy: Boolean, keys: Boolean = false, onAdd: (InstallRequest) -> Unit) {
  var plugin by rememberSaveable { mutableStateOf(false) }
  var name by rememberSaveable { mutableStateOf("") }
  var target by rememberSaveable { mutableStateOf("") }
  var ref by rememberSaveable { mutableStateOf("") }
  // Not saved across recreation: a key shouldn't sit in saved state.
  var key by remember { mutableStateOf("") }
  var keyEnv by rememberSaveable { mutableStateOf("") }
  val command = target.isNotBlank() && !target.trim().startsWith("http")
  val request = if (plugin) InstallRequest.addPlugin(target, ref, name) else InstallRequest.addMcp(name, target, key, if (command) keyEnv else "")
  Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text("Add to Hermes", style = MaterialTheme.typography.headlineSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween), modifier = Modifier.fillMaxWidth()) {
      ToggleButton(
        checked = !plugin,
        onCheckedChange = { plugin = false },
        shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
        modifier = Modifier.weight(1f).testTag("add-mcp"),
      ) { Text("MCP server") }
      ToggleButton(
        checked = plugin,
        onCheckedChange = { plugin = true },
        shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
        modifier = Modifier.weight(1f).testTag("add-plugin"),
      ) { Text("Plugin") }
    }
    if (plugin) {
      OutlinedTextField(
        value = target, onValueChange = { target = it }, singleLine = true, enabled = !busy,
        label = { Text("Repository") }, placeholder = { Text("owner/repo or https://…") },
        modifier = Modifier.fillMaxWidth().testTag("add-source"),
      )
      OutlinedTextField(
        value = ref, onValueChange = { ref = it }, singleLine = true, enabled = !busy,
        label = { Text("Version (optional)") }, placeholder = { Text("A tag, branch or commit") },
        modifier = Modifier.fillMaxWidth().testTag("add-ref"),
      )
      Text(
        "A plugin runs its code inside Hermes, so install only ones you trust. If it asks for extra permissions, grant them on Hermes' side.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    } else {
      OutlinedTextField(
        value = name, onValueChange = { name = it }, singleLine = true, enabled = !busy,
        label = { Text("Name") }, placeholder = { Text("weather") },
        modifier = Modifier.fillMaxWidth().testTag("add-name"),
      )
      OutlinedTextField(
        value = target, onValueChange = { target = it }, singleLine = true, enabled = !busy,
        label = { Text("URL or command") }, placeholder = { Text("https://… or npx -y some-server") },
        modifier = Modifier.fillMaxWidth().testTag("add-target"),
      )
      if (keys) {
        OutlinedTextField(
          value = key, onValueChange = { key = it }, singleLine = true, enabled = !busy,
          label = { Text("API key (optional)") },
          visualTransformation = PasswordVisualTransformation(),
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
          modifier = Modifier.fillMaxWidth().testTag("add-key"),
        )
        if (command && key.isNotBlank()) {
          OutlinedTextField(
            value = keyEnv, onValueChange = { keyEnv = it.uppercase() }, singleLine = true, enabled = !busy,
            label = { Text("Variable it reads the key from (optional)") }, placeholder = { Text("GITHUB_TOKEN") },
            modifier = Modifier.fillMaxWidth().testTag("add-key-env"),
          )
        }
        Text(
          if (proposes) "The bridge encrypts the key before proposing it, so only Hermes' deployment can read it." else "Hermes keeps the key in its own settings.",
          style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      } else {
        Text(
          "This bridge can't take keys. If the server needs one, set it on Hermes' side.",
          style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    Button(onClick = { keyboard?.hide(); request?.let(onAdd) }, enabled = !busy && request != null, modifier = Modifier.fillMaxWidth().testTag("add-confirm")) {
      Text(if (proposes) "Propose" else if (plugin) "Install plugin" else "Add server")
    }
    Text(
      if (proposes) "Proposing asks for biometrics, and opens it for review." else "Adding asks for biometrics.",
      style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (busy) LoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
  }
}

private fun mcpStatus(m: McpServer) = when {
  !m.enabled -> "Off"
  m.needsAuth || (m.oauth && !m.signedIn) -> "Sign-in needed"
  m.status.isNullOrBlank() -> "On"
  else -> m.status.replace('_', ' ').replaceFirstChar { it.uppercase() }
}

@Composable
private fun Header(text: String) {
  Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 6.dp))
}

@Composable
internal fun StatusText(text: String, good: Boolean) {
  Text(text, style = MaterialTheme.typography.labelLarge, color = if (good) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
}

// ---------- Activity ----------

@Composable
fun ActivityRoute(onBack: () -> Unit, viewModel: AdminViewModel = hiltViewModel()) {
  LaunchedEffect(Unit) { viewModel.loadActivity() }
  val state by viewModel.activity.collectAsStateWithLifecycle()
  val rules by viewModel.rules.collectAsStateWithLifecycle()
  ActivityScreen(state, onBack, viewModel::loadActivity, rules)
}

/** What was approved, changed and installed from these phones, newest first: the bridge's audit log. */
@Composable
fun ActivityScreen(
  state: Loadable<List<AuditEntry>>,
  onBack: () -> Unit,
  onRefresh: () -> Unit = {},
  rules: io.github.rashkash103.hermes.data.ApprovalRules? = null,
) {
  AdminScaffold("Activity", "What your phones approved and changed", "activity", onBack, false, onRefresh) {
    Loaded(state, onRefresh) { entries ->
      LazyColumn(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        rules?.let { r ->
          item { ApprovalRulesCard(r) }
          item { Header("Recent") }
        }
        if (entries.isEmpty()) {
          item { Text("Nothing yet. Approvals, edits and installs show up here.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(4.dp)) }
        }
        itemsIndexed(entries) { i, e ->
          SegmentedListItem(
            shapes = ListItemDefaults.segmentedShapes(index = i, count = entries.size),
            supportingContent = {
              Column {
                val lines = e.detail.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(3).map { l -> l.replaceFirstChar { it.uppercase() } }
                if (lines.isNotEmpty()) Text(lines.joinToString("\n"), maxLines = 4, overflow = TextOverflow.Ellipsis)
                Text(
                  (if (e.thisDevice) "This phone" else e.device) + " · " + lastRun(e.at),
                  style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            },
            modifier = Modifier.testTag("activity-$i"),
          ) { Text(e.title) }
        }
      }
    }
  }
}

/** How Hermes asks: its mode and per-tool rules. Read-only: rules change in the config repository. */
@Composable
private fun ApprovalRulesCard(r: io.github.rashkash103.hermes.data.ApprovalRules) {
  val colors = MaterialTheme.colorScheme
  Column(Modifier.fillMaxWidth().padding(bottom = 16.dp).testTag("approval-rules"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Header("How Hermes asks")
    io.github.rashkash103.hermes.data.ApprovalRules.mode(r.mode)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    if (r.error != null) {
      Text(
        "Hermes can't read its tool rules, so it refuses every tool: ${r.error}",
        style = MaterialTheme.typography.bodyMedium,
        color = colors.error,
        modifier = Modifier.testTag("approval-rules-error"),
      )
    }
    r.rules.forEach { rule ->
      Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        val (word, tint) = when (rule.verb) {
          "deny" -> "Never" to colors.error
          "allow" -> "Always" to colors.primary
          else -> "Asks" to colors.tertiary
        }
        Text(word, style = MaterialTheme.typography.labelLarge, color = tint, modifier = Modifier.width(64.dp))
        Text(rule.rule, style = MaterialTheme.typography.bodyMedium, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
      }
    }
    if (r.rules.isNotEmpty() || r.error != null) {
      Text(
        "The strictest matching rule decides. Rules are in Hermes' config.yaml under approvals.tools.",
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
      )
    }
  }
}

// ---------- words ----------

internal fun plural(n: Int, one: String, many: String = one + "s") = "$n " + if (n == 1) one else many

internal fun bytes(n: Long): String = when {
  n >= 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", n / 1048576.0)
  n >= 1024 -> String.format(java.util.Locale.US, "%.0f KB", n / 1024.0)
  n == 0L -> "Empty"
  else -> "$n bytes"
}

/** "2026-12-17T18:56:00" → "Dec 17, 6:56 PM", in this phone's zone when the time carries none. */
internal fun lastRun(iso: String): String = runCatching {
  val t = runCatching { java.time.OffsetDateTime.parse(iso).atZoneSameInstant(java.time.ZoneId.systemDefault()).toLocalDateTime() }
    .getOrElse { java.time.LocalDateTime.parse(iso) }
  t.format(java.time.format.DateTimeFormatter.ofPattern("MMM d, h:mm a", java.util.Locale.getDefault()))
}.getOrDefault(iso)
