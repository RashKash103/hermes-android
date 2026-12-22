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
class PhoneDeviceViewModel @Inject constructor(private val settings: SettingsStore) : ViewModel() {
  val mode = settings.deviceMode.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
  val location = settings.locationMode.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

  fun set(mode: DeviceMode) {
    viewModelScope.launch { settings.setDeviceMode(mode) }
  }

  fun setLocation(mode: DeviceMode) {
    viewModelScope.launch { settings.setLocationMode(mode) }
  }
}

@Composable
fun PhoneDeviceRoute(onBack: () -> Unit, viewModel: PhoneDeviceViewModel = hiltViewModel()) {
  val mode by viewModel.mode.collectAsStateWithLifecycle()
  val location by viewModel.location.collectAsStateWithLifecycle()
  PhoneDeviceScreen(mode, location, viewModel::set, viewModel::setLocation, onBack)
}

private data class ModeRow(val mode: DeviceMode, val title: String, val text: String, val tag: String)

private val modeRows = listOf(
  ModeRow(DeviceMode.Off, "Off", "Hermes can't run anything on this phone.", "phone-device-off"),
  ModeRow(DeviceMode.Ask, "Ask each time", "Hermes shows you what it wants to run. Allow takes biometrics.", "phone-device-ask"),
  ModeRow(DeviceMode.Always, "Don't ask", "Hermes runs commands here as it needs to. Its own approvals still apply.", "phone-device-always"),
)

private val locationRows = listOf(
  ModeRow(DeviceMode.Off, "Off", "Hermes can't ask where you are.", "phone-location-off"),
  ModeRow(DeviceMode.Ask, "Ask each time", "Hermes says why it wants to know. Share takes biometrics.", "phone-location-ask"),
  ModeRow(DeviceMode.Always, "Don't ask", "The phone tells Hermes where it is whenever Hermes asks.", "phone-location-always"),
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
fun PhoneDeviceScreen(mode: DeviceMode?, location: DeviceMode?, onMode: (DeviceMode) -> Unit, onLocation: (DeviceMode) -> Unit, onBack: () -> Unit) {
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
      Text("Your location", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
      Text(
        "Hermes can ask where you are when it matters to what you asked, such as what's nearby or the weather there, " +
          "while this app is open on the thread. It gets one location each time, never a trail.",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      ModeChoice(locationRows, location, onLocation)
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

/** Hermes' waiting asks for something only the phone has, one sheet at a time; Share takes biometrics. */
@Composable
fun PhoneToolAsks(tools: PhoneTools, gate: BiometricGate) {
  val asks by tools.asks.collectAsStateWithLifecycle()
  val ask = asks.firstOrNull() ?: return
  val scope = rememberCoroutineScope()
  val context = LocalContext.current
  val share = {
    scope.launch { if (gate.confirm("Share your location with Hermes", ask.why.ifEmpty { "Hermes asked where you are" })) tools.decide(ask, true) }
    Unit
  }
  val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
    if (granted.values.any { it }) share() else tools.noPermission(ask)
  }
  val allowed = {
    context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
      context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
  }
  @OptIn(ExperimentalMaterial3Api::class)
  val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden })
  @OptIn(ExperimentalMaterial3Api::class)
  ModalBottomSheet(onDismissRequest = {}, sheetState = sheet, modifier = Modifier.testTag("tool-ask")) {
    LocationAskCard(
      ask, waiting = asks.size - 1,
      onShare = { if (allowed()) share() else permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) },
      onDeny = { tools.decide(ask, false) },
    )
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LocationAskCard(ask: ToolAsk, waiting: Int, onShare: () -> Unit, onDeny: () -> Unit) {
  Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 16.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
      Box(
        Modifier.size(48.dp).clip(MaterialShapes.Pill.toShape()).background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
      ) {
        Icon(painterResource(R.drawable.ic_location), null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
      }
      Column(Modifier.weight(1f)) {
        Text("Hermes wants to know where you are", style = MaterialTheme.typography.titleLarge)
        if (ask.why.isNotEmpty()) {
          Text(ask.why, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("tool-ask-why"))
        }
      }
    }
    Text(
      "The phone sends Hermes this one location, with a street address when it can tell. Hermes keeps it in this thread.",
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (waiting > 0) {
      Text(if (waiting == 1) "1 more is waiting." else "$waiting more are waiting.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Button(onClick = onShare, Modifier.fillMaxWidth().testTag("tool-share")) { Text("Share my location") }
      TextButton(onClick = onDeny, Modifier.fillMaxWidth().testTag("tool-deny")) { Text("Don't share") }
    }
  }
}
