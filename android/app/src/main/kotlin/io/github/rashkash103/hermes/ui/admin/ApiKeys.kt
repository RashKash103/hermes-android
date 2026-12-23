package io.github.rashkash103.hermes.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.HermesKey
import io.github.rashkash103.hermes.data.InstallRequest
import io.github.rashkash103.hermes.data.InstallerInfo
import io.github.rashkash103.hermes.data.KeyFingerprint

/** Hermes' own keys the phone may set, and the installer that sets them. */
data class ApiKeysState(val keys: List<HermesKey>, val installer: InstallerInfo)

/** What each key is for, in words; a name the app doesn't know shows as itself. */
internal object ApiKeyNames {
  private val labels = mapOf(
    "VOICE_TOOLS_OPENAI_KEY" to ("OpenAI, for voice" to "GPT-Live calls, and OpenAI's speech-to-text and text-to-speech. Chat models never use it."),
    "ELEVENLABS_API_KEY" to ("ElevenLabs" to "Speech-to-text, text-to-speech and live calls."),
    "GEMINI_LIVE_API_KEY" to ("Gemini Live" to "Gemini's live calls only."),
    "OPENAI_API_KEY" to ("OpenAI" to "OpenAI's models, and its voice unless the voice key above is set."),
    "GEMINI_API_KEY" to ("Google Gemini" to "Gemini's models, its voice and image tools."),
    "XAI_API_KEY" to ("xAI" to "Grok's models and voice."),
    "GROQ_API_KEY" to ("Groq" to "Groq's models and speech-to-text."),
    "MISTRAL_API_KEY" to ("Mistral" to "Mistral's models and speech-to-text."),
    "DEEPINFRA_API_KEY" to ("DeepInfra" to "DeepInfra's models, speech and images."),
    "MINIMAX_API_KEY" to ("MiniMax" to "MiniMax's models and text-to-speech."),
    "BRAVE_SEARCH_API_KEY" to ("Brave Search" to "Web search."),
    "TAVILY_API_KEY" to ("Tavily" to "Web search and page extraction."),
    "EXA_API_KEY" to ("Exa" to "Web search."),
    "FIRECRAWL_API_KEY" to ("Firecrawl" to "Scraping and crawling pages."),
    "SERPER_API_KEY" to ("Serper" to "Google search results."),
    "JINA_API_KEY" to ("Jina" to "Reading pages and search."),
    "PARALLEL_API_KEY" to ("Parallel" to "Web search and research."),
    "BROWSERBASE_API_KEY" to ("Browserbase" to "A browser in the cloud. It sees the pages Hermes opens."),
    "BROWSERBASE_PROJECT_ID" to ("Browserbase project" to "The project the Browserbase key belongs to."),
    "BROWSER_USE_API_KEY" to ("Browser Use" to "A browser in the cloud. It sees the pages Hermes opens."),
    "FAL_KEY" to ("fal" to "Image and video generation."),
    "KREA_API_KEY" to ("Krea" to "Image generation."),
  )

  fun label(name: String) = labels[name]?.first ?: name

  fun about(name: String) = labels[name]?.second.orEmpty()

  val groups = listOf(
    Triple("voice", "Voice", "Used only for speech."),
    Triple("models", "Model providers", "Voice too, and the account Hermes' chat models bill to when they use that provider."),
    Triple("tools", "Tools", "Search, scraping, browsers and pictures."),
  )
}

@Composable
fun ApiKeysRoute(onBack: () -> Unit, viewModel: AdminViewModel = hiltViewModel()) {
  LaunchedEffect(Unit) { viewModel.loadApiKeys() }
  val state by viewModel.apiKeys.collectAsStateWithLifecycle()
  val busy by viewModel.busy.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }
  NoticeEffect(viewModel, snackbar)
  ApiKeysScreen(state, onBack, viewModel::loadApiKeys, busy, viewModel::setApiKeys, snackbar)
}

/** Providers' keys Hermes uses, by group, with whether each is set and its fingerprint: never a value. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ApiKeysScreen(
  state: Loadable<ApiKeysState>,
  onBack: () -> Unit,
  onRefresh: () -> Unit,
  busy: Boolean,
  onSave: (InstallRequest, () -> Unit) -> Unit,
  snackbar: SnackbarHostState? = null,
  initialOpen: String? = null,
) {
  var open by rememberSaveable { mutableStateOf(initialOpen) }
  AdminScaffold("API keys", "Providers' keys Hermes uses", "api-keys", onBack, state is Loadable.Loading, onRefresh, snackbar) {
    when (state) {
      Loadable.Loading -> androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { LoadingIndicator() }
      is Loadable.Failed -> io.github.rashkash103.hermes.ui.components.ErrorNote(state.message, Modifier.padding(24.dp))
      is Loadable.Ready -> {
        val (keys, installer) = state.value
        LazyColumn(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          ApiKeyNames.groups.forEach { (group, title, note) ->
            val inGroup = keys.filter { it.group == group }
            if (inGroup.isEmpty()) return@forEach
            item(key = "head-$group") {
              Column(Modifier.padding(start = 8.dp, top = 16.dp, bottom = 8.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
              }
            }
            inGroup.forEachIndexed { i, k ->
              item(key = k.name) {
                SegmentedListItem(
                  onClick = { open = k.name },
                  enabled = !busy && (installer.keys || !installer.proposes),
                  shapes = ListItemDefaults.segmentedShapes(index = i, count = inGroup.size),
                  supportingContent = {
                    Text(if (k.set) "Set · ${k.fingerprint ?: "fingerprint unknown"}" else "Not set", fontFamily = if (k.set) FontFamily.Monospace else null)
                  },
                  trailingContent = { Icon(painterResource(R.drawable.ic_edit), "Change") },
                  modifier = Modifier.testTag("api-key-${k.name}"),
                ) { Text(ApiKeyNames.label(k.name)) }
              }
            }
          }
          item(key = "how") {
            Text(
              when {
                installer.proposes && !installer.keys -> "This bridge can't send keys: it has no public key to encrypt them with."
                installer.proposes -> "A change goes for review, with each key encrypted so only Hermes' deployment can read it. The review shows each key's fingerprint, to match the one here."
                else -> "Hermes keeps them in its own settings, and uses a new key from its next restart."
              },
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(start = 8.dp, top = 16.dp, end = 8.dp),
            )
          }
        }
        keys.firstOrNull { it.name == open }?.let { k ->
          ApiKeySheet(k, installer.proposes, busy, onDismiss = { open = null }) { request -> onSave(request) { open = null } }
        }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ApiKeySheet(key: HermesKey, proposes: Boolean, busy: Boolean, onDismiss: () -> Unit, onSave: (InstallRequest) -> Unit) {
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), modifier = Modifier.testTag("api-key-sheet")) {
    ApiKeyForm(key, proposes, busy, onSave)
  }
}

/** One key's field, hidden as it's typed, with the fingerprint of what's typed to check against the review. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ApiKeyForm(key: HermesKey, proposes: Boolean, busy: Boolean, onSave: (InstallRequest) -> Unit, initialValue: String = "", autoFocus: Boolean = true) {
  // Not saved across recreation: a key shouldn't sit in saved state.
  var value by remember(key.name) { mutableStateOf(initialValue) }
  // The field takes the keyboard as the sheet opens: typing the key is all there is to do here.
  val focus = remember { androidx.compose.ui.focus.FocusRequester() }
  LaunchedEffect(key.name) { if (autoFocus) runCatching { focus.requestFocus() } }
  val request = InstallRequest.hermesKeys(mapOf(key.name to value))
  val typed = value.trim()
  Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text(ApiKeyNames.label(key.name), style = MaterialTheme.typography.headlineSmall)
    ApiKeyNames.about(key.name).takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    OutlinedTextField(
      value = value, onValueChange = { value = it }, singleLine = true, enabled = !busy,
      label = { Text(key.name) },
      placeholder = if (key.set) ({ Text("Set; type a new one to replace it") }) else null,
      supportingText = {
        Text(
          when {
            typed.isNotEmpty() -> "Fingerprint ${KeyFingerprint.of(typed)}"
            key.set -> "Now set · ${key.fingerprint ?: "fingerprint unknown"}"
            else -> "Not set"
          },
          fontFamily = FontFamily.Monospace,
          modifier = Modifier.testTag("api-key-fingerprint"),
        )
      },
      visualTransformation = PasswordVisualTransformation(),
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
      modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("api-key-field"),
    )
    // The keyboard goes as it's sent: biometrics and the outcome show over the screen, not behind it.
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    Button(onClick = { keyboard?.hide(); request?.let(onSave) }, enabled = !busy && request != null, modifier = Modifier.fillMaxWidth().testTag("api-key-save")) {
      Text(if (proposes) "Propose" else "Save")
    }
    Text(
      (if (proposes) "The bridge encrypts the key before proposing it." else "Hermes keeps it in its own settings.") +
        (if (proposes) " Proposing" else " Saving") + " asks for biometrics.",
      style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (busy) LoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
  }
}
