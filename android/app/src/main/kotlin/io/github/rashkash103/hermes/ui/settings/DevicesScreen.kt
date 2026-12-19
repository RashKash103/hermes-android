package io.github.rashkash103.hermes.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.core.bridge.BridgeApi
import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.BridgeException
import io.github.rashkash103.hermes.core.bridge.DeviceInvite
import io.github.rashkash103.hermes.core.bridge.PairedDevice
import io.github.rashkash103.hermes.data.ApprovalKey
import io.github.rashkash103.hermes.data.SettingsStore
import io.github.rashkash103.hermes.data.Signed
import io.github.rashkash103.hermes.ui.threads.relativeTime
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DevicesUiState(
  /** Null while loading. */
  val devices: List<PairedDevice>? = null,
  val error: String? = null,
  val invite: DeviceInvite? = null,
  val inviting: Boolean = false,
)

class DevicesActions(
  val onRemove: (PairedDevice) -> Unit = {},
  val onInvite: () -> Unit = {},
  val onCloseInvite: () -> Unit = {},
  val onRetry: () -> Unit = {},
)

/** The phones paired as this user: add one with an invite, remove one that's gone. */
@HiltViewModel
class DevicesViewModel @Inject constructor(
  private val settings: SettingsStore,
  private val bridge: BridgeApi,
  private val approvalKey: ApprovalKey,
) : ViewModel() {
  private val _state = MutableStateFlow(DevicesUiState())
  val state: StateFlow<DevicesUiState> = _state.asStateFlow()

  init {
    load()
  }

  fun load() {
    viewModelScope.launch {
      attempt { creds ->
        val list = bridge.devices(creds)
        _state.update { it.copy(devices = list, error = null) }
      }
    }
  }

  fun remove(device: PairedDevice) {
    viewModelScope.launch {
      attempt { _ ->
        // Removing another phone needs biometrics, like an approval.
        val done = approvalKey.use("Remove ${device.name}?", "It is unpaired and can't reach Hermes until it pairs again.") { creds, sign ->
          bridge.revokeOther(creds, device.id, sign)
        }
        when (done) {
          is Signed.Done -> _state.update { s -> s.copy(devices = s.devices?.filterNot { it.id == device.id }, error = null) }
          Signed.Cancelled -> Unit
          is Signed.Failed -> _state.update { it.copy(error = done.message) }
        }
      }
    }
  }

  fun invite() {
    if (_state.value.inviting) return
    _state.update { it.copy(inviting = true) }
    viewModelScope.launch {
      attempt { _ ->
        // The new phone gets an approval key of its own, so inviting it needs biometrics.
        when (val done = approvalKey.use("Invite a phone?", "It will be able to answer approvals as you.") { creds, sign -> bridge.invite(creds, sign) }) {
          is Signed.Done -> _state.update { it.copy(invite = done.value, error = null) }
          Signed.Cancelled -> Unit
          is Signed.Failed -> _state.update { it.copy(error = done.message) }
        }
      }
      _state.update { it.copy(inviting = false) }
    }
  }

  fun closeInvite() {
    _state.update { it.copy(invite = null) }
    // The new phone may have paired meanwhile.
    load()
  }

  private suspend fun attempt(block: suspend (BridgeCredentials) -> Unit) {
    val creds = settings.currentCredentials() ?: return
    try {
      block(creds)
    } catch (e: CancellationException) {
      throw e
    } catch (e: BridgeException) {
      _state.update { it.copy(error = message(e)) }
    } catch (e: Exception) {
      _state.update { it.copy(error = "Couldn't reach the bridge. Check your connection and try again.") }
    }
  }

  private fun message(e: BridgeException) = when (e.error) {
    "no_public_url" -> "This bridge has no public URL set (HERMES_BRIDGE_PUBLIC_URL), so it can't make invites. " +
      "Run hermes-android-bridge pair on the server instead."
    "rate_limited" -> "Too many invites just now. Wait a minute and try again."
    "not_found" -> "That phone is already gone."
    "approval_key_required" -> "The bridge wants this confirmed with biometrics. Update the app and try again."
    else -> e.message
  }
}

@Composable
fun DevicesRoute(onBack: () -> Unit, viewModel: DevicesViewModel = hiltViewModel()) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  DevicesScreen(state, onBack, DevicesActions(viewModel::remove, viewModel::invite, viewModel::closeInvite, viewModel::load))
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
fun DevicesScreen(state: DevicesUiState, onBack: () -> Unit, actions: DevicesActions, now: Instant = Instant.now()) {
  val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
  var confirm by remember { mutableStateOf<PairedDevice?>(null) }
  Scaffold(
    modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    topBar = {
      LargeFlexibleTopAppBar(
        title = { Text("Devices") },
        subtitle = { Text("Phones paired as you") },
        navigationIcon = {
          IconButton(onClick = onBack, modifier = Modifier.testTag("devices-back")) {
            Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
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
      val devices = state.devices
      when {
        devices == null && state.error == null -> Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
          LoadingIndicator(Modifier.size(48.dp).testTag("devices-loading"))
        }
        devices != null -> devices.forEachIndexed { i, d ->
          SegmentedListItem(
            shapes = ListItemDefaults.segmentedShapes(index = i, count = devices.size),
            leadingContent = { Icon(painterResource(R.drawable.ic_devices), null) },
            supportingContent = { Text(deviceLine(d, now)) },
            trailingContent = if (d.thisDevice) {
              null
            } else {
              {
                IconButton(onClick = { confirm = d }, modifier = Modifier.testTag("device-remove")) {
                  Icon(painterResource(R.drawable.ic_delete), contentDescription = "Remove ${d.name}")
                }
              }
            },
            modifier = Modifier.testTag("device-row"),
          ) { Text(d.name) }
        }
      }
      state.error?.let {
        Text(
          it,
          color = MaterialTheme.colorScheme.error,
          style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.padding(start = 4.dp, top = 12.dp).testTag("devices-error"),
        )
        if (devices == null) TextButton(onClick = actions.onRetry) { Text("Try again") }
      }
      Text(
        "Settings you change on one phone follow you to the others. Each phone has its own keys, so " +
          "approving from one never works on another.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 16.dp),
      )
      Button(onClick = actions.onInvite, enabled = !state.inviting, modifier = Modifier.testTag("devices-invite")) {
        Icon(painterResource(R.drawable.ic_qr_code), null, Modifier.size(18.dp))
        Text("Add a phone", Modifier.padding(start = 8.dp))
      }
    }
  }

  confirm?.let { d ->
    AlertDialog(
      onDismissRequest = { confirm = null },
      title = { Text("Remove ${d.name}?") },
      text = { Text("It's signed out of the bridge at once. To use it again, pair it with a new invite.") },
      confirmButton = {
        TextButton(onClick = {
          confirm = null
          actions.onRemove(d)
        }, modifier = Modifier.testTag("device-remove-confirm")) { Text("Remove") }
      },
      dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
    )
  }

  state.invite?.let { invite ->
    ModalBottomSheet(
      onDismissRequest = actions.onCloseInvite,
      sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
      modifier = Modifier.testTag("invite-sheet"),
    ) {
      InviteContent(invite)
    }
  }
}

@Composable
internal fun InviteContent(invite: DeviceInvite, zone: ZoneId = ZoneId.systemDefault()) {
  Column(
    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 24.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Text("Add a phone", style = MaterialTheme.typography.headlineSmall)
    Text(
      "On the new phone, install Hermes and scan this code. It works once, until ${expiry(invite.expiresAt, zone)}.",
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      textAlign = TextAlign.Center,
    )
    QrCode(invite.invite, Modifier.widthIn(max = 280.dp).fillMaxWidth().testTag("invite-qr"))
    Text(invite.code, style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Monospace)
  }
}

/** A QR code, dark on white with its quiet zone, as scanners expect whatever the theme. */
@Composable
fun QrCode(text: String, modifier: Modifier = Modifier) {
  val matrix = remember(text) { qrMatrix(text) }
  Canvas(
    modifier.aspectRatio(1f).clip(MaterialTheme.shapes.large).background(Color.White).padding(16.dp)
      .semantics { contentDescription = "Pairing QR code" },
  ) {
    val cell = size.width / matrix.width
    for (y in 0 until matrix.height) {
      for (x in 0 until matrix.width) {
        if (matrix[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
      }
    }
  }
}

internal fun qrMatrix(text: String): BitMatrix =
  QRCodeWriter().encode(
    text,
    BarcodeFormat.QR_CODE,
    0,
    0,
    mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M),
  )

private fun deviceLine(d: PairedDevice, now: Instant): String {
  if (d.thisDevice) return "This phone"
  val seen = d.lastSeenAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
    ?: return "Paired, not seen since"
  val minutes = java.time.Duration.between(seen, now).toMinutes()
  return when {
    minutes < 2 -> "Active now"
    minutes < 60 -> "Last seen $minutes min ago"
    minutes < 24 * 60 -> "Last seen ${minutes / 60} h ago"
    else -> "Last seen " + relativeTime(seen.epochSecond.toDouble(), now)
  }
}

private fun expiry(at: String, zone: ZoneId): String = runCatching {
  DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(Instant.parse(at).atZone(zone))
}.getOrDefault("it expires")
