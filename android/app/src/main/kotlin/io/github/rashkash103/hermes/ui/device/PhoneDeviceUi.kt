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
import io.github.rashkash103.hermes.data.SettingsStore
import io.github.rashkash103.hermes.ui.admin.AdminScaffold
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class PhoneDeviceViewModel @Inject constructor(private val settings: SettingsStore) : ViewModel() {
  val mode = settings.deviceMode.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

  fun set(mode: DeviceMode) {
    viewModelScope.launch { settings.setDeviceMode(mode) }
  }
}

@Composable
fun PhoneDeviceRoute(onBack: () -> Unit, viewModel: PhoneDeviceViewModel = hiltViewModel()) {
  val mode by viewModel.mode.collectAsStateWithLifecycle()
  PhoneDeviceScreen(mode, viewModel::set, onBack)
}

private data class ModeRow(val mode: DeviceMode, val title: String, val text: String, val tag: String)

private val modeRows = listOf(
  ModeRow(DeviceMode.Off, "Off", "Hermes can't run anything on this phone.", "phone-device-off"),
  ModeRow(DeviceMode.Ask, "Ask each time", "Hermes shows you what it wants to run. Allow takes biometrics.", "phone-device-ask"),
  ModeRow(DeviceMode.Always, "Don't ask", "Hermes runs commands here as it needs to. Its own approvals still apply.", "phone-device-always"),
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PhoneDeviceScreen(mode: DeviceMode?, onMode: (DeviceMode) -> Unit, onBack: () -> Unit) {
  AdminScaffold("Hermes on this phone", "Commands Hermes runs here", "phone-device", onBack, false, {}) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
      Text(
        "In threads you start in this app, Hermes can run commands and work with files on this phone, as it does on " +
          "its own computer. It works in this app's own storage, so it can't reach your photos, messages or other apps.",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        modeRows.forEachIndexed { i, row ->
          SegmentedListItem(
            selected = mode == row.mode,
            onClick = { onMode(row.mode) },
            shapes = ListItemDefaults.segmentedShapes(index = i, count = modeRows.size),
            supportingContent = { Text(row.text) },
            trailingContent = { if (mode == row.mode) Icon(painterResource(R.drawable.ic_check), contentDescription = "Chosen") },
            modifier = Modifier.testTag(row.tag),
          ) { Text(row.title) }
        }
      }
      Text(
        "Commands run with GNU bash 5.2.37, which comes with the app under the GNU GPL, version 3 or later. Its source is at " +
          "ftp.gnu.org/gnu/bash, and how the app builds it is in its own source.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("phone-device-bash"),
      )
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
