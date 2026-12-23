package io.github.rashkash103.hermes.ui.admin

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rashkash103.hermes.data.InstallRequest
import io.github.rashkash103.hermes.data.InstallerInfo
import io.github.rashkash103.hermes.data.VoiceSetting

/** Hermes' voice settings, and how a change is made (saved, or proposed for review). */
data class VoiceState(val settings: List<VoiceSetting>, val installer: InstallerInfo, val managed: Boolean = false)

@Composable
fun VoiceSettingsRoute(onBack: () -> Unit, viewModel: AdminViewModel = hiltViewModel()) {
  LaunchedEffect(Unit) { viewModel.loadVoice() }
  val state by viewModel.voice.collectAsStateWithLifecycle()
  val busy by viewModel.busy.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }
  NoticeEffect(viewModel, snackbar)
  VoiceSettingsScreen(state, onBack, viewModel::loadVoice, busy, viewModel::setVoice, snackbar)
}

private val VOICE_NAME = Regex("^[A-Za-z0-9][A-Za-z0-9 ._:-]{0,79}$")
private val LANGUAGE = Regex("^[a-z]{2,3}(-[A-Za-z0-9]{2,8})?$")

/** Whether [value] would pass the bridge's check for [s]. */
internal fun acceptable(s: VoiceSetting, value: String) = when {
  s.choices.isNotEmpty() -> value in s.choices
  s.language -> LANGUAGE.matches(value)
  else -> VOICE_NAME.matches(value)
}

/**
 * Voice: how calls run, where Hermes' own voice comes from, and how it hears you. Choices are chips;
 * a voice is typed, with suggestions. Save sends only what changed, after biometrics.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun VoiceSettingsScreen(
  state: Loadable<VoiceState>,
  onBack: () -> Unit,
  onRefresh: () -> Unit,
  busy: Boolean,
  onSave: (InstallRequest, () -> Unit) -> Unit,
  snackbar: SnackbarHostState? = null,
  initialEdits: Map<String, String> = emptyMap(),
) {
  AdminScaffold("Voice", "How Hermes talks and listens", "voice-settings", onBack, state is Loadable.Loading, onRefresh, snackbar) {
    when (state) {
      Loadable.Loading -> androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { LoadingIndicator() }
      is Loadable.Failed -> Text(state.message, Modifier.padding(24.dp), color = MaterialTheme.colorScheme.error)
      is Loadable.Ready -> {
        val (settings, installer, managed) = state.value
        var edits by remember(settings) { mutableStateOf(initialEdits) }
        fun value(s: VoiceSetting) = edits[s.key] ?: s.current
        fun set(s: VoiceSetting, v: String) {
          edits = if (v == s.current) edits - s.key else edits + (s.key to v)
        }
        val provider = settings.firstOrNull { it.key == "tts.provider" }?.let(::value)
        val changes = edits.filter { (k, v) -> settings.firstOrNull { it.key == k }?.let { acceptable(it, v.trim()) } == true }
          .mapValues { it.value.trim() }
        val invalid = edits.size != changes.size
        Column(Modifier.fillMaxSize()) {
          LazyColumn(
            contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f, fill = true),
          ) {
            GROUPS.forEach { (group, title, note) ->
              val inGroup = settings.filter { it.group == group && (it.whenProvider == null || it.whenProvider == provider) }
              if (inGroup.isEmpty()) return@forEach
              item(key = "head-$group") {
                Column(Modifier.padding(start = 4.dp, top = 12.dp)) {
                  Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                  Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
              }
              inGroup.forEach { s ->
                item(key = s.key) {
                  SettingCard(s, value(s), changed = s.key in edits, enabled = !busy && !managed) { set(s, it) }
                }
              }
            }
            item(key = "how") {
              Text(
                when {
                  managed -> "Hermes' settings are managed elsewhere here, so the phone can't change them."
                  installer.proposes -> "A change goes for review as a pull request; Hermes uses it once that's merged."
                  else -> "Hermes keeps them in its settings, and uses them from its next call."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 8.dp, end = 4.dp),
              )
            }
          }
          AnimatedVisibility(edits.isNotEmpty()) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 2.dp) {
              Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.End) {
                if (invalid) {
                  Text(
                    "A voice is letters, digits, spaces, '.', '_', ':' or '-'; a language is a code like en or pt-BR.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                  )
                }
                val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
                Button(
                  onClick = { keyboard?.hide(); InstallRequest.voice(changes)?.let { r -> onSave(r) { edits = emptyMap() } } },
                  enabled = !busy && !invalid && changes.isNotEmpty(),
                  modifier = Modifier.testTag("voice-save"),
                ) {
                  val n = changes.size
                  Text((if (installer.proposes) "Propose" else "Save") + " $n change" + if (n == 1) "" else "s")
                }
              }
            }
          }
        }
      }
    }
  }
}

/** The screen's sections: Calls, Hermes' voice, Hearing. */
private val GROUPS = listOf(
  Triple("call", "Calls", "How a call with Hermes runs, and each live engine's voice."),
  Triple("speak", "Hermes' voice", "What Hermes sounds like when it reads a reply aloud, in a chained call too."),
  Triple("hear", "Hearing", "What turns your voice into text for Hermes."),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingCard(s: VoiceSetting, value: String, changed: Boolean, enabled: Boolean, onChange: (String) -> Unit) {
  val colors = MaterialTheme.colorScheme
  Surface(
    color = if (changed) colors.secondaryContainer else colors.surfaceContainer,
    shape = MaterialTheme.shapes.large,
    modifier = Modifier.fillMaxWidth().testTag("voice-${s.key}"),
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Text(s.label, style = MaterialTheme.typography.titleMedium)
      if (s.choices.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          s.choices.forEach { c ->
            FilterChip(
              selected = c == value,
              onClick = { onChange(c) },
              enabled = enabled,
              label = { Text(VoiceSetting.choiceLabel(c)) },
              modifier = Modifier.testTag("voice-choice-$c"),
            )
          }
        }
        if (s.key == "voice.voice_chat_mode") Text(modeNote(value), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
      } else {
        OutlinedTextField(
          value = value,
          onValueChange = onChange,
          enabled = enabled,
          singleLine = true,
          isError = value.isNotEmpty() && !acceptable(s, value.trim()),
          label = { Text(if (s.language) "Language code" else "Voice") },
          supportingText = if (s.default.isNotEmpty()) ({ Text("Hermes' default: ${s.default}") }) else null,
          keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
          modifier = Modifier.fillMaxWidth().testTag("voice-field-${s.key}"),
        )
        if (s.suggest.isNotEmpty()) {
          FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            s.suggest.forEach { v ->
              FilterChip(
                selected = v == value,
                onClick = { onChange(v) },
                enabled = enabled,
                label = { Text(v) },
                border = androidx.compose.material3.FilterChipDefaults.filterChipBorder(enabled = enabled, selected = v == value, borderColor = MaterialTheme.colorScheme.outline),
                // A changed card is secondaryContainer, the selected chip's own colour: primary's stands out on it.
                colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
                  selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                  selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
              )
            }
          }
        }
      }
    }
  }
}

private fun modeNote(mode: String) = when (mode) {
  "auto" -> "Hermes picks: a live engine it has a key for, else its own voice."
  "chained" -> "The phone listens, Hermes answers, and Hermes' voice reads the answer."
  "gpt-live" -> "OpenAI's live voice talks with you and hands work to Hermes. Needs the OpenAI key for voice."
  "grok-live" -> "xAI's live voice talks with you and hands work to Hermes. Needs the xAI key."
  "gemini-live" -> "Google's live voice talks with you and hands work to Hermes. Needs the Gemini Live key."
  "elevenlabs-live" -> "ElevenLabs' live voice talks with you and hands work to Hermes. Needs the ElevenLabs key."
  else -> ""
}
