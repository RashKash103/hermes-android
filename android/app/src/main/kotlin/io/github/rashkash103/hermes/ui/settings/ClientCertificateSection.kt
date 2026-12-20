package io.github.rashkash103.hermes.ui.settings

import android.app.Activity
import android.security.KeyChain
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.core.bridge.ClientCertificate
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

@HiltViewModel
class ClientCertificateViewModel @Inject constructor(
  private val certificate: ClientCertificate,
  private val client: OkHttpClient,
) : ViewModel() {
  val alias: StateFlow<String?> = certificate.alias

  fun choose(alias: String?) {
    certificate.choose(alias)
    // Connections opened with the old choice would keep it: open new ones.
    viewModelScope.launch(Dispatchers.IO) { client.connectionPool.evictAll() }
  }
}

/**
 * The client certificate offered to a reverse proxy that asks for one: picked from Android's
 * credential store, or installed there from a .p12 file first.
 */
@Composable
fun ClientCertificateSection(modifier: Modifier = Modifier, viewModel: ClientCertificateViewModel = hiltViewModel()) {
  val alias by viewModel.alias.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val choose = {
    val activity = context as? Activity
    if (activity != null) KeyChain.choosePrivateKeyAlias(activity, { picked -> if (picked != null) viewModel.choose(picked) }, null, null, null, alias)
  }
  // The system installer asks for the file's password and a name, then the picker opens.
  val install = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
    if (result.resultCode == Activity.RESULT_OK) choose()
  }
  val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    val bytes = uri?.let { runCatching { context.contentResolver.openInputStream(it)?.use { s -> s.readBytes() } }.getOrNull() }
    if (bytes != null) install.launch(KeyChain.createInstallIntent().putExtra(KeyChain.EXTRA_PKCS12, bytes))
  }
  ClientCertificateRow(
    alias = alias,
    onChoose = choose,
    onInstall = { pickFile.launch(arrayOf("application/x-pkcs12", "application/octet-stream")) },
    onClear = { viewModel.choose(null) },
    modifier = modifier,
  )
}

@Composable
fun ClientCertificateRow(alias: String?, onChoose: () -> Unit, onInstall: () -> Unit, onClear: () -> Unit, modifier: Modifier = Modifier) {
  Surface(
    shape = MaterialTheme.shapes.large,
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    modifier = modifier.fillMaxWidth().testTag("client-certificate"),
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text("Client certificate", style = MaterialTheme.typography.titleMedium)
      Text(
        if (alias == null) {
          "For a bridge behind a proxy that asks for one. None is offered now. Installing a .p12 file asks for its password, if it has one."
        } else {
          "Offered to the bridge: $alias"
        },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
        OutlinedButton(onClick = onChoose, modifier = Modifier.testTag("client-certificate-choose")) { Text(if (alias == null) "Choose" else "Change") }
        TextButton(onClick = onInstall, modifier = Modifier.testTag("client-certificate-install")) { Text("Install from a file") }
        if (alias != null) TextButton(onClick = onClear, modifier = Modifier.testTag("client-certificate-clear")) { Text("Stop offering") }
      }
    }
  }
}
