package io.github.rashkash103.hermes.ui.device

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.core.signing.BiometricGate
import io.github.rashkash103.hermes.data.DeviceAsk
import io.github.rashkash103.hermes.data.DeviceDecision
import io.github.rashkash103.hermes.data.DeviceMode
import io.github.rashkash103.hermes.data.PhoneDevice
import io.github.rashkash103.hermes.data.PhoneTools
import io.github.rashkash103.hermes.data.Ability
import io.github.rashkash103.hermes.data.PhoneAbilities
import io.github.rashkash103.hermes.push.PhoneAskWorker
import android.content.Intent
import android.net.Uri
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import io.github.rashkash103.hermes.data.ToolAsk
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import io.github.rashkash103.hermes.data.SettingsStore
import io.github.rashkash103.hermes.ui.admin.AdminScaffold
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class PhoneDeviceViewModel @Inject constructor(
  private val settings: SettingsStore,
  private val tasker: io.github.rashkash103.hermes.data.TaskerRunner,
) : ViewModel() {
  val mode = settings.deviceMode.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
  val taskerTasks = settings.taskerTasks.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  fun taskerStatus() = tasker.status()

  fun addTask(t: io.github.rashkash103.hermes.data.TaskerTask) {
    viewModelScope.launch { settings.setTaskerTasks(taskerTasks.value.filterNot { it.name == t.name } + t) }
  }

  fun removeTask(name: String) {
    viewModelScope.launch { settings.setTaskerTasks(taskerTasks.value.filterNot { it.name == name }) }
  }
  val abilities = settings.abilityModes.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

  fun set(mode: DeviceMode) {
    viewModelScope.launch { settings.setDeviceMode(mode) }
  }

  fun setAbility(s: Ability.Setting, mode: DeviceMode) {
    viewModelScope.launch { settings.setAbilityMode(s, mode) }
  }
}

/** What Android lets a routine do with the app closed: read the location, and open the Clock app. */
data class BackgroundAccess(val locationAlways: Boolean, val overlay: Boolean)

@Composable
fun PhoneDeviceRoute(onBack: () -> Unit, viewModel: PhoneDeviceViewModel = hiltViewModel()) {
  val mode by viewModel.mode.collectAsStateWithLifecycle()
  val abilities by viewModel.abilities.collectAsStateWithLifecycle()
  val context = LocalContext.current
  fun read() = BackgroundAccess(
    context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED,
    android.provider.Settings.canDrawOverlays(context),
  )
  var access by remember { mutableStateOf(read()) }
  var taskerStatus by remember { mutableStateOf(viewModel.taskerStatus()) }
  val tasks by viewModel.taskerTasks.collectAsStateWithLifecycle()
  LifecycleResumeEffect(Unit) {
    access = read()
    taskerStatus = viewModel.taskerStatus()
    onPauseOrDispose {}
  }
  val runPermission = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
    taskerStatus = viewModel.taskerStatus()
  }
  PhoneDeviceScreen(
    mode, abilities, access, viewModel::set, viewModel::setAbility,
    tasker = TaskerSettings(taskerStatus, tasks),
    taskerActions = TaskerActions(
      onAllowRun = { runPermission.launch(io.github.rashkash103.hermes.data.TaskerProtocol.RUN_PERMISSION) },
      onOpenTasker = {
        io.github.rashkash103.hermes.data.TaskerProtocol.packages.firstNotNullOfOrNull { context.packageManager.getLaunchIntentForPackage(it) }
          ?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
      },
      onAdd = viewModel::addTask,
      onRemove = viewModel::removeTask,
    ),
    onAllowLocationAlways = {
      context.startActivity(
        Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
      )
    },
    onAllowOverlay = {
      context.startActivity(
        Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
      )
    },
    onBack = onBack,
  )
}

private data class ModeRow(val mode: DeviceMode, val title: String, val text: String, val tag: String)

private val modeRows = listOf(
  ModeRow(DeviceMode.Off, "Off", "Hermes can't run anything on this phone.", "phone-device-off"),
  ModeRow(DeviceMode.Ask, "Ask each time", "Hermes shows you what it wants to run. Allow takes biometrics.", "phone-device-ask"),
  ModeRow(DeviceMode.Always, "Don't ask", "Hermes runs commands here as it needs to. Its own approvals still apply.", "phone-device-always"),
)

private data class AbilityRow(val setting: Ability.Setting, val title: String, val text: String, val icon: Int, val tag: String, val canAlways: Boolean = true)

private val abilityRows = listOf(
  AbilityRow(Ability.Setting.Location, "Your location", "Where you are, when it matters to what you asked: one place each time, never a trail.", R.drawable.ic_location, "location"),
  AbilityRow(Ability.Setting.Alarm, "Alarms", "Alarms in your Clock app, at the time Hermes gives.", R.drawable.ic_alarm, "alarm"),
  AbilityRow(Ability.Setting.Calendar, "Calendar", "Reading the calendars on this phone, and adding events to your main one.", R.drawable.ic_calendar_month, "calendar"),
  AbilityRow(Ability.Setting.Tasker, "Tasker", "Running the Tasker tasks you add below.", R.drawable.ic_bolt, "tasker"),
  AbilityRow(Ability.Setting.Photo, "Photos", "A photo you pick for Hermes, only while the app is open.", R.drawable.ic_image, "photo", canAlways = false),
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ModeChoice(rows: List<ModeRow>, mode: DeviceMode?, onMode: (DeviceMode) -> Unit) {
  Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
    rows.forEachIndexed { i, row ->
      SegmentedListItem(
        selected = mode == row.mode,
        onClick = { onMode(row.mode) },
        shapes = ListItemDefaults.segmentedShapes(index = i, count = rows.size),
        supportingContent = { Text(row.text) },
        trailingContent = { if (mode == row.mode) Icon(painterResource(R.drawable.ic_check), contentDescription = "Chosen") },
        modifier = Modifier.testTag(row.tag),
      ) { Text(row.title) }
    }
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PhoneDeviceScreen(
  mode: DeviceMode?,
  abilities: Map<Ability.Setting, DeviceMode>?,
  access: BackgroundAccess,
  onMode: (DeviceMode) -> Unit,
  onAbility: (Ability.Setting, DeviceMode) -> Unit,
  onAllowLocationAlways: () -> Unit = {},
  onAllowOverlay: () -> Unit = {},
  tasker: TaskerSettings = TaskerSettings(io.github.rashkash103.hermes.data.TaskerStatus.NotInstalled, emptyList()),
  taskerActions: TaskerActions = TaskerActions(),
  onBack: () -> Unit,
) {
  AdminScaffold("Hermes on this phone", "What Hermes can use here", "phone-device", onBack, false, {}) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
      Text("Commands", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
      Text(
        "In threads you start in this app, Hermes can run commands and work with files on this phone, as it does on " +
          "its own computer. It works in this app's own storage, so it can't reach your photos, messages or other apps.",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      ModeChoice(modeRows, mode, onMode)
      Text(
        "Commands run with GNU bash 5.2.37, which comes with the app under the GNU GPL, version 3 or later. Its source is at " +
          "ftp.gnu.org/gnu/bash, and how the app builds it is in its own source.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("phone-device-bash"),
      )
      Text("What only the phone has", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
      Text(
        "Hermes can ask for these in your threads and routines, and from other chats. Asking each time, the app shows what " +
          "Hermes wants, or, with the app closed, a notification; Allow takes biometrics or an unlocked phone.",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      abilityRows.forEach { row -> AbilityChoice(row, abilities?.get(row.setting), onAbility) }
      val modes = abilities.orEmpty()
      if (modes[Ability.Setting.Location] != DeviceMode.Off && !access.locationAlways) {
        AccessNote(
          "Routines can't read your location with the app closed until Android's location permission for Hermes is \"Allow all the time\".",
          "phone-location-always-allow", onAllowLocationAlways,
        )
      }
      if (modes[Ability.Setting.Alarm] != DeviceMode.Off && !access.overlay) {
        AccessNote(
          "With the app closed, a routine's alarm waits in a notification you tap, unless Hermes may display over other apps. That's how it opens the Clock app, as Tasker does.",
          "phone-overlay-allow", onAllowOverlay,
        )
      }
      if (modes[Ability.Setting.Tasker] != DeviceMode.Off) TaskerSection(tasker, taskerActions)
    }
  }
}

/** Hermes' waiting asks to use this phone, one sheet at a time; Allow takes biometrics. */
@Composable
fun PhoneDeviceAsks(device: PhoneDevice, gate: BiometricGate) {
  val asks by device.asks.collectAsStateWithLifecycle()
  val ask = asks.firstOrNull() ?: return
  val scope = rememberCoroutineScope()
  val allow = { d: DeviceDecision ->
    scope.launch {
      if (gate.confirm("Let Hermes use this phone", ask.summary.ifEmpty { "Run a command" })) device.decide(ask, d)
    }
    Unit
  }
  DeviceAskSheet(ask, waiting = asks.size - 1, onAllow = allow, onDeny = { device.decide(ask, DeviceDecision.Deny) })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeviceAskSheet(ask: DeviceAsk, waiting: Int, onAllow: (DeviceDecision) -> Unit, onDeny: () -> Unit) {
  // Dismissing it is no answer: Hermes waits, so the sheet stays until one of the buttons.
  val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden })
  ModalBottomSheet(onDismissRequest = {}, sheetState = sheet, modifier = Modifier.testTag("device-ask")) {
    DeviceAskCard(ask, waiting, onAllow, onDeny)
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DeviceAskCard(ask: DeviceAsk, waiting: Int, onAllow: (DeviceDecision) -> Unit, onDeny: () -> Unit) {
  Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 16.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
      Box(
        Modifier.size(48.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(MaterialTheme.colorScheme.tertiaryContainer),
        contentAlignment = Alignment.Center,
      ) {
        Icon(painterResource(R.drawable.ic_terminal), null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
      }
      Column(Modifier.weight(1f)) {
        Text("Hermes wants to use this phone", style = MaterialTheme.typography.titleLarge)
        Text(ask.summary.ifEmpty { "Run a command" }, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("device-ask-summary"))
      }
    }
    if (ask.detail.isNotEmpty()) {
      Box(
        Modifier.fillMaxWidth().heightIn(max = 240.dp).clip(MaterialTheme.shapes.large)
          .background(MaterialTheme.colorScheme.surfaceContainerHighest)
          .verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(16.dp),
      ) {
        Text(ask.detail, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("device-ask-detail"))
      }
    }
    if (waiting > 0) {
      Text(if (waiting == 1) "1 more is waiting." else "$waiting more are waiting.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Button(onClick = { onAllow(DeviceDecision.Once) }, Modifier.fillMaxWidth().testTag("device-allow-once")) { Text("Allow once") }
      FilledTonalButton(onClick = { onAllow(DeviceDecision.Chat) }, Modifier.fillMaxWidth().testTag("device-allow-chat")) { Text("Allow for this thread") }
      TextButton(onClick = onDeny, Modifier.fillMaxWidth().testTag("device-deny")) { Text("Don't allow") }
    }
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AbilityChoice(row: AbilityRow, mode: DeviceMode?, onAbility: (Ability.Setting, DeviceMode) -> Unit) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
      Icon(painterResource(row.icon), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
      Column(Modifier.weight(1f)) {
        Text(row.title, style = MaterialTheme.typography.titleSmall)
        Text(row.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
    val options = buildList {
      add(DeviceMode.Off to "Off")
      add(DeviceMode.Ask to "Ask each time")
      if (row.canAlways) add(DeviceMode.Always to "Don't ask")
    }
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
      options.forEachIndexed { i, (m, label) ->
        SegmentedButton(
          selected = mode == m,
          onClick = { onAbility(row.setting, m) },
          shape = SegmentedButtonDefaults.itemShape(i, options.size),
          modifier = Modifier.testTag("ability-${row.tag}-${m.wire}"),
        ) { Text(label, maxLines = 1) }
      }
    }
  }
}

@Composable
internal fun AccessNote(text: String, tag: String, onAllow: () -> Unit, button: String = "Allow") {
  Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
      Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.weight(1f))
      TextButton(onClick = onAllow, modifier = Modifier.testTag(tag)) { Text(button) }
    }
  }
}

/** Hermes' waiting asks for something only the phone has, one sheet at a time; Allow takes biometrics. */
@Composable
fun PhoneToolAsks(tools: PhoneTools, gate: BiometricGate) {
  val asks by tools.asks.collectAsStateWithLifecycle()
  val ask = asks.firstOrNull() ?: return
  val scope = rememberCoroutineScope()
  val context = LocalContext.current
  val allow = {
    scope.launch { if (gate.confirm(confirmTitle(ask.ability), ask.why.ifEmpty { headline(ask) })) tools.decide(ask, true) }
    Unit
  }
  val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
    val needed = ask.ability.permissions
    val ok = if (ask.ability == Ability.Location) granted.values.any { it } else needed.all { granted[it] == true }
    if (ok) allow() else tools.noPermission(ask)
  }
  val photo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
    if (uri == null) tools.decide(ask, false) else scope.launch { tools.answer(ask, PhoneAbilities.photo(context, uri)) }
  }
  val granted = {
    val needed = ask.ability.permissions
    if (ask.ability == Ability.Location) needed.any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    else needed.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
  }
  @OptIn(ExperimentalMaterial3Api::class)
  val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden })
  @OptIn(ExperimentalMaterial3Api::class)
  ModalBottomSheet(onDismissRequest = {}, sheetState = sheet, modifier = Modifier.testTag("tool-ask")) {
    ToolAskCard(
      ask, waiting = asks.size - 1,
      onAllow = {
        when {
          ask.ability == Ability.Photo -> photo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
          granted() -> allow()
          else -> permission.launch(ask.ability.permissions.toTypedArray())
        }
      },
      onDeny = { tools.decide(ask, false) },
    )
  }
}

private fun confirmTitle(a: Ability) = when (a) {
  Ability.Location -> "Share your location with Hermes"
  Ability.Alarm -> "Let Hermes set an alarm"
  Ability.CalendarEvents -> "Let Hermes read your calendar"
  Ability.AddCalendarEvent -> "Let Hermes add to your calendar"
  Ability.Photo -> "Send Hermes a photo"
  Ability.TaskerTasks -> "Show Hermes your Tasker tasks"
  Ability.TaskerRun -> "Let Hermes run a Tasker task"
}

private fun headline(ask: ToolAsk) = PhoneAskWorker.headline(ask.ability, ask.payload)

private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

/** An ISO time as a person reads it: "Wed 24 Dec, 09:00". */
private fun readable(iso: String, allDay: Boolean = false): String {
  val ms = PhoneAbilities.instant(iso) ?: return iso
  val z = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault())
  val f = if (allDay || iso.length <= 10) "EEE d MMM" else "EEE d MMM, HH:mm"
  return z.format(java.time.format.DateTimeFormatter.ofPattern(f, java.util.Locale.getDefault()))
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ToolAskCard(ask: ToolAsk, waiting: Int, onAllow: () -> Unit, onDeny: () -> Unit) {
  val p = ask.payload
  val icon = when (ask.ability) {
    Ability.Location -> R.drawable.ic_location
    Ability.Alarm -> R.drawable.ic_alarm
    Ability.CalendarEvents, Ability.AddCalendarEvent -> R.drawable.ic_calendar_month
    Ability.Photo -> R.drawable.ic_image
    Ability.TaskerTasks, Ability.TaskerRun -> R.drawable.ic_bolt
  }
  val (yes, no) = when (ask.ability) {
    Ability.Location -> "Share my location" to "Don't share"
    Ability.Alarm -> "Set the alarm" to "Don't set it"
    Ability.CalendarEvents -> "Let Hermes read it" to "Don't allow"
    Ability.AddCalendarEvent -> "Add it" to "Don't add it"
    Ability.Photo -> "Choose a photo" to "Don't send one"
    Ability.TaskerTasks -> "Show them" to "Don't allow"
    Ability.TaskerRun -> "Run it" to "Don't run it"
  }
  val note = when (ask.ability) {
    Ability.Location -> "The phone sends Hermes this one location, with a street address when it can tell, and the name of your saved place if you're at one."
    Ability.Alarm -> p.text("label").takeIf { it.isNotBlank() }?.let { "Labelled “$it”, i" }.orEmpty().ifEmpty { "I" } +
      "n your Clock app, the next time the clock shows it."
    Ability.CalendarEvents -> "Every event from ${readable(p.text("start"))} to ${readable(p.text("end"))}, in all the calendars on this phone."
    Ability.AddCalendarEvent -> buildString {
      val allDay = (p["all_day"] as? JsonPrimitive)?.content == "true"
      append(readable(p.text("start"), allDay))
      if (!allDay) append(" – ").append(readable(p.text("end")).substringAfter(", "))
      p.text("location").takeIf { it.isNotBlank() }?.let { append("\n").append(it) }
    }
    Ability.Photo -> "You pick one, and only that one goes to Hermes."
    Ability.TaskerTasks -> "The names of the tasks you allowed, and what you wrote they do."
    Ability.TaskerRun -> PhoneAbilities.inputsText(p).let { if (it.isBlank()) "In Tasker, with no inputs." else "In Tasker, with $it." }
  }
  Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 16.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
      Box(
        Modifier.size(48.dp).clip(MaterialShapes.Pill.toShape()).background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
      ) {
        Icon(painterResource(icon), null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
      }
      Column(Modifier.weight(1f)) {
        Text(headline(ask), style = MaterialTheme.typography.titleLarge)
        if (ask.why.isNotEmpty()) {
          Text(ask.why, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("tool-ask-why"))
        }
      }
    }
    Text(note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("tool-ask-detail"))
    if (waiting > 0) {
      Text(if (waiting == 1) "1 more is waiting." else "$waiting more are waiting.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Button(onClick = onAllow, Modifier.fillMaxWidth().testTag("tool-share")) { Text(yes) }
      TextButton(onClick = onDeny, Modifier.fillMaxWidth().testTag("tool-deny")) { Text(no) }
    }
  }
}
