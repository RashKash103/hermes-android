package io.github.rashkash103.hermes.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.EndpointApis
import io.github.rashkash103.hermes.data.EndpointDraft
import io.github.rashkash103.hermes.data.InstallRequest
import io.github.rashkash103.hermes.data.InstallerInfo
import io.github.rashkash103.hermes.data.KeyFingerprint
import io.github.rashkash103.hermes.data.ModelEndpoint

/** Hermes' custom model endpoints, and how changes to them are made. [supported]: the bridge and plugin take them. */
data class EndpointsState(
  val endpoints: List<ModelEndpoint>,
  val installer: InstallerInfo,
  val managed: Boolean = false,
  val supported: Boolean = true,
)

/** The sheet open on the screen: a new endpoint, or the phone's endpoint [name]. */
private const val NEW = "\u0000new"

@Composable
fun ModelEndpointsRoute(onBack: () -> Unit, viewModel: AdminViewModel = hiltViewModel()) {
  LaunchedEffect(Unit) { viewModel.loadEndpoints() }
  val state by viewModel.endpoints.collectAsStateWithLifecycle()
  val busy by viewModel.busy.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }
  NoticeEffect(viewModel, snackbar)
  ModelEndpointsScreen(state, onBack, viewModel::loadEndpoints, busy, viewModel::setEndpoint, snackbar)
}

/** Model endpoints beyond Hermes' own providers: the phone's own to add, change and remove; others as Hermes has them. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModelEndpointsScreen(
  state: Loadable<EndpointsState>,
  onBack: () -> Unit,
  onRefresh: () -> Unit,
  busy: Boolean,
  onSave: (InstallRequest, () -> Unit) -> Unit,
  snackbar: SnackbarHostState? = null,
  initialOpen: String? = null,
) {
  var open by rememberSaveable { mutableStateOf(initialOpen) }
  AdminScaffold("Model endpoints", "Models beyond Hermes' own providers", "endpoints", onBack, state is Loadable.Loading, onRefresh, snackbar) {
    when (state) {
      Loadable.Loading -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { LoadingIndicator() }
      is Loadable.Failed -> io.github.rashkash103.hermes.ui.components.ErrorNote(state.message, Modifier.padding(24.dp))
      is Loadable.Ready -> {
        val s = state.value
        val canChange = s.supported && s.installer.endpoints && !s.managed
        val canKey = !s.installer.proposes || s.installer.keys
        val mine = s.endpoints.filter { it.editable }
        val others = s.endpoints.filter { !it.editable }
        LazyColumn(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          item(key = "about") {
            Text(
              "Any server that speaks OpenAI's or Anthropic's API: a model host, a gateway, or your own machine. " +
                "Its models join the picker in every thread.",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(start = 8.dp, top = 8.dp, end = 8.dp, bottom = 12.dp),
            )
          }
          if (canChange) {
            item(key = "add") {
              FilledTonalButton(onClick = { open = NEW }, enabled = !busy, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp).testTag("endpoint-add")) {
                Icon(painterResource(R.drawable.ic_add), null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Add an endpoint")
              }
            }
          }
          if (mine.isNotEmpty()) {
            item(key = "head-mine") { GroupHead("Added from your phone", null) }
            mine.forEachIndexed { i, e ->
              item(key = e.id) { EndpointRow(e, i, mine.size, enabled = canChange && !busy) { open = e.name } }
            }
          }
          if (others.isNotEmpty()) {
            item(key = "head-others") { GroupHead("Set up on Hermes' side", "Change these where Hermes is set up.") }
            others.forEachIndexed { i, e ->
              item(key = e.id) { EndpointRow(e, i, others.size, enabled = false) {} }
            }
          }
          if (s.endpoints.isEmpty()) {
            item(key = "none") {
              Text("Hermes has no endpoints of its own yet.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp, top = 8.dp))
            }
          }
          item(key = "how") {
            Text(
              when {
                !s.supported || !s.installer.endpoints -> "Update the bridge to add endpoints from here."
                s.managed -> "Hermes' settings are managed elsewhere here, so endpoints can't be changed from the phone."
                s.installer.proposes && !s.installer.keys -> "A change goes for review. This bridge can't send keys: it has no public key to encrypt them with."
                s.installer.proposes -> "A change goes for review, with the key encrypted so only Hermes' deployment can read it."
                else -> "Hermes keeps an endpoint's key in its own settings, out of its terminal, and sends it only to that endpoint."
              },
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(start = 8.dp, top = 16.dp, end = 8.dp).testTag("endpoints-how"),
            )
          }
        }
        val editing = mine.firstOrNull { it.name == open }
        if (canChange && (open == NEW || editing != null)) {
          EndpointSheet(editing, s.installer.proposes, canKey, busy, onDismiss = { open = null }) { request -> onSave(request) { open = null } }
        }
      }
    }
  }
}

@Composable
private fun GroupHead(title: String, note: String?) {
  Column(Modifier.padding(start = 8.dp, top = 16.dp, bottom = 8.dp)) {
    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun EndpointRow(e: ModelEndpoint, index: Int, count: Int, enabled: Boolean, onClick: () -> Unit) {
  val models = when (e.models.size) {
    0 -> "Models from the endpoint"
    1 -> e.models.single()
    else -> "${e.models.size} models"
  }
  val key = when {
    !e.keySet -> "no key"
    e.fingerprint != null -> "key ${e.fingerprint}"
    else -> "key set"
  }
  SegmentedListItem(
    onClick = onClick,
    enabled = enabled,
    shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
    leadingContent = { Icon(painterResource(R.drawable.ic_dns), null) },
    supportingContent = {
      Column {
        Text(e.baseUrl, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        Text("$models · $key")
      }
    },
    trailingContent = if (e.editable) ({ Icon(painterResource(R.drawable.ic_edit), "Change") }) else null,
    modifier = Modifier.testTag("endpoint-${e.id}"),
  ) { Text(e.label) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EndpointSheet(
  editing: ModelEndpoint?,
  proposes: Boolean,
  canKey: Boolean,
  busy: Boolean,
  onDismiss: () -> Unit,
  onSave: (InstallRequest) -> Unit,
) {
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), modifier = Modifier.testTag("endpoint-sheet")) {
    EndpointForm(editing, proposes, canKey, busy, onSave)
  }
}

/** An endpoint's fields: address, name, how it speaks, models, context and key (hidden, with its fingerprint). */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun EndpointForm(
  editing: ModelEndpoint?,
  proposes: Boolean,
  canKey: Boolean,
  busy: Boolean,
  onSave: (InstallRequest) -> Unit,
  initial: EndpointDraft? = null,
) {
  // The key isn't saved across recreation: it shouldn't sit in saved state. The rest is plain.
  var draft by remember(editing?.id) { mutableStateOf(initial ?: editing?.let(EndpointDraft::of) ?: EndpointDraft()) }
  var key by remember(editing?.id) { mutableStateOf(initial?.key.orEmpty()) }
  // A new endpoint's name follows its address until it's typed in.
  var nameTyped by remember(editing?.id) { mutableStateOf(editing != null || initial != null) }
  val full = draft.copy(key = if (canKey) key else "")
  val problem = full.problem()
  val request = full.toRequest()
  val keyboard = LocalSoftwareKeyboardController.current
  Column(
    Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Text(if (editing == null) "Add an endpoint" else editing.label, style = MaterialTheme.typography.headlineSmall)
    OutlinedTextField(
      value = draft.url,
      onValueChange = { v -> draft = draft.copy(url = v, name = if (nameTyped) draft.name else EndpointDraft.nameFor(v)) },
      singleLine = true, enabled = !busy,
      label = { Text("Address") },
      placeholder = { Text("https://api.example.com/v1") },
      supportingText = { Text("Where its API lives, usually ending in /v1. https only.") },
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
      modifier = Modifier.fillMaxWidth().testTag("endpoint-url"),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      OutlinedTextField(
        value = draft.name,
        onValueChange = { nameTyped = true; draft = draft.copy(name = it.lowercase()) },
        singleLine = true, enabled = !busy && editing == null,
        label = { Text("Name") },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        modifier = Modifier.weight(1f).testTag("endpoint-name"),
      )
      OutlinedTextField(
        value = draft.label,
        onValueChange = { draft = draft.copy(label = it) },
        singleLine = true, enabled = !busy,
        label = { Text("Shown as") },
        placeholder = { Text(draft.name.ifEmpty { "Optional" }) },
        modifier = Modifier.weight(1f).testTag("endpoint-label"),
      )
    }
    Text("Speaks", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      EndpointApis.all.forEach { (mode, label) ->
        FilterChip(
          selected = draft.apiMode == mode,
          onClick = { draft = draft.copy(apiMode = mode) },
          enabled = !busy,
          label = { Text(label) },
          modifier = Modifier.testTag("endpoint-api-${mode.ifEmpty { "auto" }}"),
        )
      }
    }
    OutlinedTextField(
      value = draft.models,
      onValueChange = { draft = draft.copy(models = it) },
      enabled = !busy,
      label = { Text("Models") },
      placeholder = { Text("Optional") },
      supportingText = {
        Text("Separated by commas. Hermes asks the endpoint for its own list, and uses that when it answers: these are for one that doesn't.")
      },
      keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
      modifier = Modifier.fillMaxWidth().testTag("endpoint-models"),
    )
    OutlinedTextField(
      value = draft.context,
      onValueChange = { v -> draft = draft.copy(context = v.filter(Char::isDigit).take(8)) },
      singleLine = true, enabled = !busy,
      label = { Text("Context, in tokens") },
      placeholder = { Text("Hermes finds it") },
      supportingText = { Text("Leave it empty to use what the endpoint says each model takes. A number here counts for all its models.") },
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
      modifier = Modifier.fillMaxWidth().testTag("endpoint-context"),
    )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val priceChars = { v: String -> v.filter { it.isDigit() || it == '.' }.take(9) }
        OutlinedTextField(
          value = draft.priceIn,
          onValueChange = { draft = draft.copy(priceIn = priceChars(it)) },
          singleLine = true, enabled = !busy,
          label = { Text("Input price") },
          prefix = { Text("$") },
          placeholder = { Text("0.60") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          modifier = Modifier.weight(1f).testTag("endpoint-price-in"),
        )
        OutlinedTextField(
          value = draft.priceOut,
          onValueChange = { draft = draft.copy(priceOut = priceChars(it)) },
          singleLine = true, enabled = !busy,
          label = { Text("Output price") },
          prefix = { Text("$") },
          placeholder = { Text("1.20") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          modifier = Modifier.weight(1f).testTag("endpoint-price-out"),
        )
      }
      Text(
        "Per million tokens, for models the endpoint doesn't price itself; 0 for free. Only the model picker " +
          "shows it: Hermes' usage counts only prices the endpoint gives.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
      )
    }
    if (canKey) {
      val typed = key.trim()
      OutlinedTextField(
        value = key, onValueChange = { key = it; if (it.isNotBlank()) draft = draft.copy(clearKey = false) },
        singleLine = true, enabled = !busy,
        label = { Text("API key") },
        placeholder = { Text(if (editing?.keySet == true) "Set; type a new one to replace it" else "Optional") },
        supportingText = {
          Text(
            when {
              typed.isNotEmpty() -> "Fingerprint ${KeyFingerprint.of(typed)}"
              editing?.keySet == true && draft.clearKey -> "It will have no key"
              editing?.keySet == true -> "Now set · ${editing.fingerprint ?: "fingerprint unknown"}"
              else -> "None, for a server that needs no key"
            },
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.testTag("endpoint-key-fingerprint"),
          )
        },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth().testTag("endpoint-key"),
      )
      if (editing?.keySet == true && typed.isEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Checkbox(checked = draft.clearKey, onCheckedChange = { draft = draft.copy(clearKey = it) }, enabled = !busy, modifier = Modifier.testTag("endpoint-clear-key"))
          Text("Remove its key", style = MaterialTheme.typography.bodyMedium)
        }
      }
    } else {
      Text("This bridge can't send keys, so only an endpoint that needs none can be added here.", style = MaterialTheme.typography.bodySmall)
    }
    if (problem != null && (draft.url.isNotBlank() || draft.name.isNotBlank())) {
      Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("endpoint-problem"))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      // The keyboard goes as it's sent: biometrics and the outcome show over the screen, not behind it.
      Button(onClick = { keyboard?.hide(); request?.let(onSave) }, enabled = !busy && request != null, modifier = Modifier.weight(1f).testTag("endpoint-save")) {
        Text(if (proposes) "Propose" else "Save")
      }
      if (editing != null) {
        Button(
          onClick = { keyboard?.hide(); onSave(InstallRequest.removeEndpoint(editing.name)) },
          enabled = !busy,
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
          modifier = Modifier.testTag("endpoint-remove"),
        ) {
          Icon(painterResource(R.drawable.ic_delete), null, Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text("Remove")
        }
      }
    }
    Text(
      (if (proposes) "Proposing" else "Saving") + " asks for biometrics. Hermes sends this endpoint every message of a thread that uses one of its models.",
      style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (busy) LoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
  }
}
