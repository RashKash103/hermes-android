package io.github.rashkash103.hermes.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.BuildConfig
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.core.bridge.BridgeApi
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.data.Gateway
import io.github.rashkash103.hermes.data.GlobalEvents
import io.github.rashkash103.hermes.data.HermesSkin
import io.github.rashkash103.hermes.data.SettingsStore
import io.github.rashkash103.hermes.data.SettingsSync
import io.github.rashkash103.hermes.data.ThinkingStyle
import io.github.rashkash103.hermes.data.Versions
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonObject

data class SettingsUiState(
  val useHermesColors: Boolean = false,
  val skin: HermesSkin? = null,
  val bridgeUrl: String? = null,
  val thinking: ThinkingStyle = ThinkingStyle(),
  val autoFile: Boolean = true,
  /** False until the stored settings are read: the switches wait for them rather than flip into place. */
  val loaded: Boolean = true,
  val versions: Versions? = null,
  /** Developer options are on: Settings shows their row. */
  val developer: Boolean = false,
  /** Whether Hermes may run commands on this phone. */
  val deviceMode: io.github.rashkash103.hermes.data.DeviceMode = io.github.rashkash103.hermes.data.DeviceMode.Off,
  val locationMode: io.github.rashkash103.hermes.data.DeviceMode = io.github.rashkash103.hermes.data.DeviceMode.Ask,
  /** Whether this build can update itself from GitHub (a release build). */
  val canUpdate: Boolean = false,
  val checkUpdates: Boolean = true,
  /** A notification when Hermes has been out of reach a while. */
  val downAlerts: Boolean = true,
  val updates: io.github.rashkash103.hermes.update.UpdateState = io.github.rashkash103.hermes.update.UpdateState(),
  /** Asking GitHub now; then what it said, if anything worth saying. */
  val checking: Boolean = false,
  val checked: String? = null,
)

/** What the settings screen can change. */
class SettingsActions(
  val onUseHermesColors: (Boolean) -> Unit = {},
  val onThinkingWords: (Boolean) -> Unit = {},
  val onThinkingFaces: (Boolean) -> Unit = {},
  val onAutoFile: (Boolean) -> Unit = {},
  val onUnpair: () -> Unit = {},
  val onDevices: () -> Unit = {},
  val onMemory: () -> Unit = {},
  val onUsage: () -> Unit = {},
  val onLearning: () -> Unit = {},
  val onSoul: () -> Unit = {},
  val onExtensions: () -> Unit = {},
  val onActivity: () -> Unit = {},
  val onApiKeys: () -> Unit = {},
  val onEndpoints: () -> Unit = {},
  val onVoice: () -> Unit = {},
  val onBoard: () -> Unit = {},
  val onDesktop: () -> Unit = {},
  val onPhoneDevice: () -> Unit = {},
  /** Opens Android's default apps, where the assistant is picked: an app can't ask for that role. */
  val onAssistant: () -> Unit = {},
  /** A tap on the app's version: seven turn developer options on. */
  val onVersionTap: () -> Unit = {},
  val onDeveloper: () -> Unit = {},
  val onCheckUpdates: (Boolean) -> Unit = {},
  val onDownAlerts: (Boolean) -> Unit = {},
  val onCheckNow: () -> Unit = {},
  val onUpdate: () -> Unit = {},
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
  private val settings: SettingsStore,
  private val sync: SettingsSync,
  global: GlobalEvents,
  private val bridge: BridgeApi,
  private val gateway: Gateway,
  private val updates: io.github.rashkash103.hermes.update.UpdateCenter,
) : ViewModel() {
  private val versions = MutableStateFlow(Versions(BuildConfig.VERSION_NAME))
  private val checkingNow = MutableStateFlow(false to (null as String?))

  val state: StateFlow<SettingsUiState> =
    combine(settings.useHermesColors, global.state, settings.credentials, settings.thinkingStyle, settings.autoFile) { on, g, creds, thinking, file ->
      SettingsUiState(on, g.skin, creds?.bridgeUrl, thinking, file)
    }
      .combine(versions) { s, v -> s.copy(versions = v) }
      .combine(settings.developerMode) { s, d -> s.copy(developer = d) }
      .combine(settings.deviceMode) { s, m -> s.copy(deviceMode = m) }
      .combine(settings.locationMode) { s, m -> s.copy(locationMode = m) }
      .combine(settings.checkUpdates) { s, on -> s.copy(checkUpdates = on, canUpdate = BuildConfig.UPDATES) }
      .combine(settings.downAlerts) { s, on -> s.copy(downAlerts = on) }
      .combine(updates.state) { s, u -> s.copy(updates = u) }
      .combine(checkingNow) { s, (busy, said) -> s.copy(checking = busy, checked = said) }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState(loaded = false))

  init {
    // Each asked on its own: a bridge or a plugin too old to say leaves just that one unknown.
    viewModelScope.launch {
      val creds = settings.currentCredentials() ?: return@launch
      runCatching { bridge.about(creds) }.getOrNull()?.let { b -> versions.value = versions.value.copy(bridge = b) }
    }
    viewModelScope.launch {
      gateway.state.first { it is ConnectionState.Connected }
      runCatching { gateway.call(Versions.ABOUT_METHOD).jsonObject }.getOrNull()
        ?.let(Versions::hermesOf)?.let { h -> versions.value = versions.value.copy(hermes = h) }
    }
  }

  private var taps = 0

  /** Counts taps on the app's version; says how many are left once a few are in, as Android does. */
  fun tapVersion(say: (String) -> Unit) {
    if (state.value.developer) {
      say("Developer options are already on.")
      return
    }
    taps++
    val left = DEVELOPER_TAPS - taps
    when {
      left <= 0 -> {
        taps = 0
        viewModelScope.launch { settings.setDeveloperMode(true) }
        say("Developer options are on.")
      }
      left <= 3 -> say(if (left == 1) "One more tap for developer options." else "$left more taps for developer options.")
    }
  }

  fun setUseHermesColors(on: Boolean) {
    viewModelScope.launch {
      settings.setUseHermesColors(on)
      sync.changed("hermes_colors")
    }
  }

  fun setThinkingWords(on: Boolean) {
    viewModelScope.launch {
      settings.setThinkingWords(on)
      sync.changed("thinking_words")
    }
  }

  fun setThinkingFaces(on: Boolean) {
    viewModelScope.launch {
      settings.setThinkingFaces(on)
      sync.changed("thinking_faces")
    }
  }

  fun setCheckUpdates(on: Boolean) {
    viewModelScope.launch { settings.setCheckUpdates(on) }
  }

  fun setDownAlerts(on: Boolean) {
    viewModelScope.launch { settings.setDownAlerts(on) }
  }

  /** Asks GitHub now, and says what it found. */
  fun checkNow() {
    if (checkingNow.value.first) return
    checkingNow.value = true to null
    viewModelScope.launch {
      val said = try {
        if (updates.checkApp() == null) "This is the newest version." else null
      } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      } catch (_: Exception) {
        "Couldn't reach GitHub. Try again later."
      }
      checkingNow.value = false to said
    }
  }

  fun update() = updates.install()

  fun setAutoFile(on: Boolean) {
    viewModelScope.launch {
      settings.setAutoFile(on)
      sync.changed("auto_file")
    }
  }
}

@Composable
fun SettingsRoute(
  onBack: (() -> Unit)?,
  onUnpair: () -> Unit,
  onDevices: () -> Unit,
  onMemory: () -> Unit = {},
  onUsage: () -> Unit = {},
  onLearning: () -> Unit = {},
  onSoul: () -> Unit = {},
  onExtensions: () -> Unit = {},
  onActivity: () -> Unit = {},
  onDeveloper: () -> Unit = {},
  onApiKeys: () -> Unit = {},
  onEndpoints: () -> Unit = {},
  onVoice: () -> Unit = {},
  onBoard: () -> Unit = {},
  onDesktop: () -> Unit = {},
  onPhoneDevice: () -> Unit = {},
  viewModel: SettingsViewModel = hiltViewModel(),
) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  val context = androidx.compose.ui.platform.LocalContext.current
  var toast by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<android.widget.Toast?>(null) }
  val say: (String) -> Unit = { text ->
    toast?.cancel()
    toast = android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_SHORT).also { it.show() }
  }
  // Whether Hermes is the phone's assistant: read before the first frame, so the row is there as the
  // page opens rather than popping in and moving what's below it, and again on return from
  // Android's settings.
  fun assistantRole(): Boolean? {
    val roles = context.getSystemService(android.app.role.RoleManager::class.java)
    return roles?.takeIf { it.isRoleAvailable(android.app.role.RoleManager.ROLE_ASSISTANT) }?.isRoleHeld(android.app.role.RoleManager.ROLE_ASSISTANT)
  }
  var assistant by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(assistantRole()) }
  androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
    assistant = assistantRole()
    onPauseOrDispose {}
  }
  val openAssistant = {
    runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
      .recoverCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS)) }
    Unit
  }
  SettingsScreen(
    state,
    onBack,
    SettingsActions(viewModel::setUseHermesColors, viewModel::setThinkingWords, viewModel::setThinkingFaces, viewModel::setAutoFile, onUnpair, onDevices, onMemory, onUsage, onLearning, onSoul, onExtensions, onActivity,
      onApiKeys = onApiKeys, onEndpoints = onEndpoints, onVoice = onVoice, onBoard = onBoard, onDesktop = onDesktop, onPhoneDevice = onPhoneDevice, onAssistant = openAssistant, onVersionTap = { viewModel.tapVersion(say) }, onDeveloper = onDeveloper,
      onCheckUpdates = viewModel::setCheckUpdates, onDownAlerts = viewModel::setDownAlerts, onCheckNow = viewModel::checkNow, onUpdate = viewModel::update,
    ),
    certificate = { ClientCertificateSection(Modifier.padding(bottom = 16.dp)) },
    assistant = assistant,
  )
}

@Composable
fun SettingsScreen(
  state: SettingsUiState,
  onBack: (() -> Unit)?,
  actions: SettingsActions,
  certificate: @Composable () -> Unit = {},
  /** Whether Hermes is the phone's assistant; null where the phone has no such role. */
  assistant: Boolean? = null,
) {
  val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
  Scaffold(
    modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    topBar = {
      LargeFlexibleTopAppBar(
        title = { Text("Settings") },
        // A tab of its own: no way back, as there's nowhere it was opened from.
        navigationIcon = {
          onBack?.let { back ->
            IconButton(onClick = back, modifier = Modifier.testTag("settings-back")) {
              Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
            }
          }
        },
        scrollBehavior = scrollBehavior,
      )
    },
  ) { padding ->
    Column(
      Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      // Stored settings arrive a moment after the screen: a switch drawn before them would slide
      // from its default to the real value.
      if (!state.loaded) return@Column
      SectionHeader("Appearance")
      // A skin with no colour to seed from (a broken skin file sends {}) is as good as none.
      val skin = state.skin?.takeIf { it.accent(dark = false) != null || it.accent(dark = true) != null }
      SegmentedListItem(
        checked = state.useHermesColors && skin != null,
        onCheckedChange = actions.onUseHermesColors,
        enabled = skin != null,
        shapes = ListItemDefaults.segmentedShapes(index = 0, count = 1),
        leadingContent = { SkinSwatch(skin) },
        colors = toggleRowColors(),
        supportingContent = {
          Text(
            when {
              skin == null -> "Connect to Hermes once to load its colours."
              else -> "Colours from Hermes' “${skin.name}” skin. Off uses your wallpaper's colours."
            },
          )
        },
        trailingContent = {
          Switch(checked = state.useHermesColors && skin != null, onCheckedChange = null, enabled = skin != null)
        },
        modifier = Modifier.testTag("settings-hermes-colors"),
      ) { Text("Use Hermes theme colours") }

      SectionHeader("While Hermes works")
      SegmentedListItem(
        leadingContent = { Icon(painterResource(R.drawable.ic_lightbulb), null) },
        colors = toggleRowColors(),
        checked = state.thinking.words,
        onCheckedChange = actions.onThinkingWords,
        shapes = ListItemDefaults.segmentedShapes(index = 0, count = 2),
        supportingContent = { Text("Words from Hermes' skin, like “Pondering…”, instead of “Working…”.") },
        trailingContent = { Switch(checked = state.thinking.words, onCheckedChange = null) },
        modifier = Modifier.testTag("settings-thinking-words"),
      ) { Text("Hermes' thinking words") }
      SegmentedListItem(
        leadingContent = { Icon(painterResource(R.drawable.ic_turtle), null) },
        colors = toggleRowColors(),
        checked = state.thinking.words && state.thinking.faces,
        onCheckedChange = actions.onThinkingFaces,
        enabled = state.thinking.words,
        shapes = ListItemDefaults.segmentedShapes(index = 1, count = 2),
        supportingContent = { Text("The face Hermes picks with them, like (◔_◔).") },
        trailingContent = {
          Switch(checked = state.thinking.words && state.thinking.faces, onCheckedChange = null, enabled = state.thinking.words)
        },
        modifier = Modifier.testTag("settings-thinking-faces"),
      ) { Text("Show Hermes' faces") }

      SectionHeader("Folders")
      SegmentedListItem(
        leadingContent = { Icon(painterResource(R.drawable.ic_drive_file_move), null) },
        colors = toggleRowColors(),
        checked = state.autoFile,
        onCheckedChange = actions.onAutoFile,
        shapes = ListItemDefaults.segmentedShapes(index = 0, count = 1),
        supportingContent = { Text("When you start a thread outside a folder, Hermes picks the folder it fits. You can undo it.") },
        trailingContent = { Switch(checked = state.autoFile, onCheckedChange = null) },
        modifier = Modifier.testTag("settings-auto-file"),
      ) { Text("File new threads") }

      SectionHeader("This phone")
      val phoneRows = if (assistant != null) 2 else 1
      SegmentedListItem(
        leadingContent = { Icon(painterResource(R.drawable.ic_location), null) },
        onClick = actions.onPhoneDevice,
        shapes = ListItemDefaults.segmentedShapes(index = 0, count = phoneRows),
        supportingContent = {
          fun said(m: io.github.rashkash103.hermes.data.DeviceMode) = when (m) {
            io.github.rashkash103.hermes.data.DeviceMode.Off -> "off"
            io.github.rashkash103.hermes.data.DeviceMode.Ask -> "asks first"
            io.github.rashkash103.hermes.data.DeviceMode.Always -> "doesn't ask"
          }
          Text("Commands: ${said(state.deviceMode)} · Location: ${said(state.locationMode)}")
        },
        trailingContent = { Icon(painterResource(R.drawable.ic_chevron_right), null) },
        modifier = Modifier.testTag("settings-phone-device"),
      ) { Text("Hermes on this phone") }
      if (assistant != null) {
        SegmentedListItem(
          leadingContent = { Icon(painterResource(R.drawable.ic_forum), null) },
          onClick = actions.onAssistant,
          shapes = ListItemDefaults.segmentedShapes(index = 1, count = phoneRows),
          supportingContent = {
            Text(
              if (assistant) "Long-press power, or swipe in from a bottom corner, to start a thread by voice."
              else "Pick Hermes under Digital assistant app, then long-press power to start a thread by voice.",
            )
          },
          trailingContent = {
            if (assistant) Text("On", color = MaterialTheme.colorScheme.primary) else Icon(painterResource(R.drawable.ic_chevron_right), null)
          },
          modifier = Modifier.testTag("settings-assistant"),
        ) { Text("Hermes as your assistant") }
      }

      SectionHeader("Hermes")
      val hermesRows = listOf(
        HermesRow("Memory to review", "What Hermes asked to remember, waiting for your yes or no.", R.drawable.ic_psychology, "settings-memory", actions.onMemory),
        HermesRow("Memory & learning", "What Hermes remembers and the skills it learned.", R.drawable.ic_hub, "settings-learning", actions.onLearning),
        HermesRow("Soul", "Hermes' personality and standing instructions.", R.drawable.ic_neurology, "settings-soul", actions.onSoul),
        HermesRow("Usage", "What Hermes spent, and on what.", R.drawable.ic_bar_chart, "settings-usage", actions.onUsage),
        HermesRow("Board", "The tasks Hermes is working through.", R.drawable.ic_checklist, "settings-board", actions.onBoard),
        HermesRow("Desktop", "Watch Hermes' screen as it works.", R.drawable.ic_desktop, "settings-desktop", actions.onDesktop),
        HermesRow("Plugins & MCP", "What Hermes has installed and connected.", R.drawable.ic_extension, "settings-extensions", actions.onExtensions),
        HermesRow("Voice", "How calls run, Hermes' voice, and how it hears you.", R.drawable.ic_mic, "settings-voice", actions.onVoice),
        HermesRow("API keys", "Providers' keys for voice, models and tools.", R.drawable.ic_key, "settings-api-keys", actions.onApiKeys),
        HermesRow("Model endpoints", "Models from other servers, your own included.", R.drawable.ic_dns, "settings-endpoints", actions.onEndpoints),
      )
      hermesRows.forEachIndexed { i, row ->
        SegmentedListItem(
          onClick = row.onClick,
          shapes = ListItemDefaults.segmentedShapes(index = i, count = hermesRows.size),
          leadingContent = { Icon(painterResource(row.icon), null) },
          supportingContent = { Text(row.supporting) },
          trailingContent = { Icon(painterResource(R.drawable.ic_chevron_right), null) },
          modifier = Modifier.testTag(row.tag),
        ) { Text(row.title) }
      }

      SectionHeader("Bridge")
      state.bridgeUrl?.let {
        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, bottom = 12.dp))
      }
      SegmentedListItem(
        onClick = actions.onDevices,
        shapes = ListItemDefaults.segmentedShapes(index = 0, count = 2),
        leadingContent = { Icon(painterResource(R.drawable.ic_devices), null) },
        supportingContent = { Text("Add a phone, or remove one you no longer use. Your settings follow you.") },
        trailingContent = { Icon(painterResource(R.drawable.ic_chevron_right), null) },
        modifier = Modifier.testTag("settings-devices"),
      ) { Text("Devices") }
      SegmentedListItem(
        onClick = actions.onActivity,
        shapes = ListItemDefaults.segmentedShapes(index = 1, count = 2),
        leadingContent = { Icon(painterResource(R.drawable.ic_history), null) },
        supportingContent = { Text("What your phones approved, changed and installed.") },
        trailingContent = { Icon(painterResource(R.drawable.ic_chevron_right), null) },
        modifier = Modifier.padding(top = 2.dp, bottom = 16.dp).testTag("settings-activity"),
      ) { Text("Activity") }
      if (state.developer) {
        SegmentedListItem(
          onClick = actions.onDeveloper,
          shapes = ListItemDefaults.segmentedShapes(index = 0, count = 1),
          leadingContent = { Icon(painterResource(R.drawable.ic_code), null) },
          supportingContent = { Text("The turtle gallery, and more for trying the app out.") },
          trailingContent = { Icon(painterResource(R.drawable.ic_chevron_right), null) },
          modifier = Modifier.padding(bottom = 16.dp).testTag("settings-developer"),
        ) { Text("Developer options") }
      }
      certificate()
      SectionHeader("Notices and updates")
      val updateRows = if (state.canUpdate) 3 else 1
      SegmentedListItem(
        leadingContent = { Icon(painterResource(R.drawable.ic_notifications), null) },
        colors = toggleRowColors(),
        checked = state.downAlerts,
        onCheckedChange = actions.onDownAlerts,
        shapes = ListItemDefaults.segmentedShapes(index = 0, count = updateRows),
        supportingContent = { Text("A notification once your bridge has said Hermes is down for ${io.github.rashkash103.hermes.update.UpdateNotices.DOWN_ALERT_MINUTES} minutes.") },
        trailingContent = { Switch(checked = state.downAlerts, onCheckedChange = null) },
        modifier = Modifier.testTag("settings-down-alerts"),
      ) { Text("Tell me when Hermes is down") }
      if (state.canUpdate) {
        SegmentedListItem(
          leadingContent = { Icon(painterResource(R.drawable.ic_refresh), null) },
          colors = toggleRowColors(),
          checked = state.checkUpdates,
          onCheckedChange = actions.onCheckUpdates,
          shapes = ListItemDefaults.segmentedShapes(index = 1, count = updateRows),
          supportingContent = { Text("Once a day, from this app's releases on GitHub. Updates install only with your OK.") },
          trailingContent = { Switch(checked = state.checkUpdates, onCheckedChange = null) },
          modifier = Modifier.testTag("settings-check-updates"),
        ) { Text("Look for app updates") }
        val release = state.updates.release
        val download = state.updates.download
        var reading by androidx.compose.runtime.remember { mutableStateOf(false) }
        if (reading && release != null) {
          io.github.rashkash103.hermes.ui.components.WhatsNew(release, onUpdate = { reading = false; actions.onUpdate() }, onDismiss = { reading = false })
        }
        SegmentedListItem(
          onClick = when {
            release == null -> actions.onCheckNow
            release.notes.isBlank() -> actions.onUpdate
            else -> ({ reading = true })
          },
          enabled = !state.checking && download !is io.github.rashkash103.hermes.update.UpdateDownload.Running,
          shapes = ListItemDefaults.segmentedShapes(index = 2, count = updateRows),
          leadingContent = { Icon(painterResource(R.drawable.ic_download), null) },
          supportingContent = {
            Text(
              when {
                download is io.github.rashkash103.hermes.update.UpdateDownload.Running -> "Downloading… ${(download.progress * 100).toInt()}%"
                download is io.github.rashkash103.hermes.update.UpdateDownload.Failed -> download.reason
                download == io.github.rashkash103.hermes.update.UpdateDownload.NeedsPermission -> "Allow this app to install updates, from the banner on Threads."
                release != null -> "Hermes ${release.version} is out. Tap to download and install it."
                state.checking -> "Asking GitHub…"
                else -> state.checked ?: "You're on ${state.versions?.app ?: "this version"}."
              },
            )
          },
          modifier = Modifier.padding(bottom = 16.dp).testTag("settings-update-now"),
        ) { Text(if (release != null) "Update to ${release.version}" else "Check now") }
      } else {
        Spacer(Modifier.height(16.dp))
      }
      state.versions?.let { v ->
        SectionHeader("About")
        val rows = listOf("App" to v.app, "Bridge" to v.bridge, "Hermes" to v.hermes)
        val behind = state.updates.behind
        rows.forEachIndexed { i, (name, version) ->
          SegmentedListItem(
            onClick = if (name == "App") actions.onVersionTap else ({}),
            enabled = name == "App",
            colors = ListItemDefaults.colors(disabledContentColor = MaterialTheme.colorScheme.onSurface),
            shapes = ListItemDefaults.segmentedShapes(index = i, count = rows.size),
            supportingContent = if (name == "Bridge" && behind != null) {
              {
                Text(
                  "Older than this app. " + if (behind.missing.isEmpty()) "Update it to match." else "Waiting on its update: ${behind.missing.joinToString(", ")}.",
                  modifier = Modifier.testTag("settings-bridge-behind"),
                )
              }
            } else {
              null
            },
            trailingContent = { Text(version ?: "…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) },
            modifier = Modifier.testTag("settings-version-${name.lowercase()}"),
          ) { Text(name) }
        }
      }
      // Last on the page, well away from the version rows, and behind two confirmations.
      var unpairing by rememberSaveable { mutableStateOf(false) }
      Spacer(Modifier.height(40.dp))
      OutlinedButton(
        onClick = { unpairing = true },
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        modifier = Modifier.testTag("settings-unpair"),
      ) { Text("Unpair this phone") }
      Spacer(Modifier.height(24.dp))
      if (unpairing) UnpairConfirm(onDismiss = { unpairing = false }, onUnpair = { unpairing = false; actions.onUnpair() })
    }
  }
}

/**
 * Unpairing asks twice: what it does, then typing "unpair". A stray tap (on the version row, say)
 * never gets past either.
 */
@Composable
internal fun UnpairConfirm(onDismiss: () -> Unit, onUnpair: () -> Unit, initialStep: Int = 1, initialTyped: String = "") {
  var step by rememberSaveable { mutableStateOf(initialStep) }
  var typed by rememberSaveable { mutableStateOf(initialTyped) }
  if (step == 1) {
    AlertDialog(
      onDismissRequest = onDismiss,
      title = { Text("Unpair this phone?") },
      text = {
        Text(
          "This phone forgets the bridge and its keys: it can't reach Hermes or approve anything until you pair it again " +
            "with a new code, from the bridge or another paired phone. Your threads stay in Hermes.",
        )
      },
      confirmButton = { TextButton(onClick = { step = 2 }, modifier = Modifier.testTag("unpair-continue")) { Text("Continue") } },
      dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("unpair-cancel")) { Text("Keep paired") } },
      modifier = Modifier.testTag("unpair-step-1"),
    )
  } else {
    val ready = typed.trim().equals("unpair", ignoreCase = true)
    AlertDialog(
      onDismissRequest = onDismiss,
      title = { Text("Type unpair to confirm") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
          Text("You'll need a new pairing code to use this phone with Hermes again.")
          OutlinedTextField(
            value = typed,
            onValueChange = { typed = it },
            singleLine = true,
            label = { Text("unpair") },
            modifier = Modifier.fillMaxWidth().testTag("unpair-word"),
          )
        }
      },
      confirmButton = {
        Button(
          onClick = onUnpair,
          enabled = ready,
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
          modifier = Modifier.testTag("unpair-confirm"),
        ) { Text("Unpair") }
      },
      dismissButton = { TextButton(onClick = onDismiss) { Text("Keep paired") } },
      modifier = Modifier.testTag("unpair-step-2"),
    )
  }
}

private class HermesRow(val title: String, val supporting: String, val icon: Int, val tag: String, val onClick: () -> Unit)

@Composable
private fun SectionHeader(text: String) {
  Text(
    text,
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp).semantics { heading() },
  )
}

/** The skin's accents, light and dark, as two dots. */
@Composable
private fun SkinSwatch(skin: HermesSkin?) {
  Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
    listOf(false, true).forEach { dark ->
      val color = skin?.accent(dark)?.let { Color(it.toColorInt()) } ?: MaterialTheme.colorScheme.outlineVariant
      Box(Modifier.size(24.dp).clip(CircleShape).background(color))
    }
  }
}

/** A switch row looks the same on or off: the switch says which, not a filled row. */
@Composable
private fun toggleRowColors() = ListItemDefaults.segmentedColors().let { b ->
  b.copy(
    selectedContainerColor = b.containerColor,
    selectedContentColor = b.contentColor,
    selectedLeadingContentColor = b.leadingContentColor,
    selectedTrailingContentColor = b.trailingContentColor,
    selectedSupportingContentColor = b.supportingContentColor,
  )
}
