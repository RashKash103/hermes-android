package io.github.rashkash103.hermes.ui.admin

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.HermesKey
import io.github.rashkash103.hermes.data.InstallerInfo
import io.github.rashkash103.hermes.data.KeyFingerprint
import io.github.rashkash103.hermes.data.VoicePlan
import io.github.rashkash103.hermes.data.VoiceProvider
import io.github.rashkash103.hermes.data.VoiceSetting
import io.github.rashkash103.hermes.data.VoiceSetup
import io.github.rashkash103.hermes.data.VoiceStep

/** What the voice setup sent: proposed for review (at [urls]) or saved, and whether it held a key. */
data class VoiceDone(val proposed: Boolean, val keys: Boolean, val urls: List<String> = emptyList())

/** Hermes' voice settings and keys, and how a change is made (saved, or proposed for review). */
data class VoiceState(
  val settings: List<VoiceSetting>,
  val installer: InstallerInfo,
  val managed: Boolean = false,
  val keys: List<HermesKey> = emptyList(),
)

@Composable
fun VoiceSettingsRoute(
  onBack: () -> Unit,
  viewModel: AdminViewModel = hiltViewModel(),
  samples: VoiceSampleViewModel = hiltViewModel(),
) {
  LaunchedEffect(Unit) { viewModel.loadVoice() }
  val state by viewModel.voice.collectAsStateWithLifecycle()
  val busy by viewModel.busy.collectAsStateWithLifecycle()
  val sample by samples.state.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }
  NoticeEffect(viewModel, snackbar)
  VoiceSettingsScreen(state, onBack, viewModel::loadVoice, busy, viewModel::setVoice, snackbar, samples = VoiceSamples(sample, samples::play, samples::stop))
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
 * Voice setup, a step at a time: how calls run, what hears, what speaks, then a review. Each step
 * shows only the picked provider's own voice and key. Everything goes as one change at the end,
 * after biometrics.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun VoiceSettingsScreen(
  state: Loadable<VoiceState>,
  onBack: () -> Unit,
  onRefresh: () -> Unit,
  busy: Boolean,
  onSave: (Map<String, String>, Map<String, String>, (VoiceDone) -> Unit) -> Unit,
  snackbar: SnackbarHostState? = null,
  initialEdits: Map<String, String> = emptyMap(),
  initialTyped: Map<String, String> = emptyMap(),
  initialStep: Int = 0,
  /** Playing a speaking voice before it's saved; null where it can't (previews). */
  samples: VoiceSamples? = null,
  initialDone: VoiceDone? = null,
) {
  AdminScaffold("Voice", "How Hermes talks and listens", "voice-settings", onBack, state is Loadable.Loading, onRefresh, snackbar) {
    when (state) {
      Loadable.Loading -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { LoadingIndicator() }
      is Loadable.Failed -> io.github.rashkash103.hermes.ui.components.ErrorNote(state.message, Modifier.padding(24.dp))
      is Loadable.Ready -> VoiceWizard(state.value, busy, onSave, initialEdits, initialTyped, initialStep, samples, onBack, initialDone)
    }
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun VoiceWizard(
  state: VoiceState,
  busy: Boolean,
  onSave: (Map<String, String>, Map<String, String>, (VoiceDone) -> Unit) -> Unit,
  initialEdits: Map<String, String>,
  initialTyped: Map<String, String>,
  initialStep: Int,
  samples: VoiceSamples?,
  onBack: () -> Unit,
  initialDone: VoiceDone?,
) {
  // Saved or proposed: the setup ends here, saying what happened, rather than starting over.
  var done by remember { mutableStateOf(initialDone) }
  done?.let { d ->
    Finished(d, onClose = onBack)
    return
  }
  val (settings, installer, managed, keys) = state
  val steps = VoiceSetup.STEPS.filter { VoiceSetup.offered(it, settings).isNotEmpty() }
  var step by rememberSaveable { mutableIntStateOf(initialStep.coerceIn(0, steps.size)) }
  var edits by remember(settings) { mutableStateOf(initialEdits) }
  // Keys typed live only here, never in saved state.
  var typed by remember(keys) { mutableStateOf(initialTyped) }
  val byKey = settings.associateBy { it.key }
  fun value(k: String) = edits[k] ?: byKey[k]?.current.orEmpty()
  fun set(k: String, v: String) {
    edits = if (v == byKey[k]?.current) edits - k else edits + (k to v)
  }
  val plan = VoiceSetup.plan(settings, keys, edits, typed)
  val invalid = plan.settings.any { (k, v) -> byKey[k]?.let { !acceptable(it, v) } ?: true }
  val reviewing = step == steps.size
  val enabled = !busy && !managed
  BackHandler(step > 0) { step-- }

  Column(Modifier.fillMaxSize()) {
    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      LinearWavyProgressIndicator(progress = { (step + 1f) / (steps.size + 1) }, modifier = Modifier.fillMaxWidth().testTag("voice-progress"))
      Text(
        "Step ${step + 1} of ${steps.size + 1} · ${if (reviewing) "Review" else steps[step].title}",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
      )
      Text(if (reviewing) "Ready to ${if (installer.proposes) "propose" else "save"}?" else steps[step].question, style = MaterialTheme.typography.headlineSmall)
      if (!reviewing && step > 0) {
        Text(VoiceSetup.callNote(value(VoiceSetup.CALL.setting)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      if (managed) {
        Text("Hermes' settings are managed elsewhere here, so the phone can't change them.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
      }
    }
    AnimatedContent(step, transitionSpec = { stepTransition(targetState > initialState) }, modifier = Modifier.weight(1f), label = "voice-step") { at ->
      if (at == steps.size) {
        Review(steps, settings, keys, plan, ::value, installer, onEdit = { step = it })
      } else {
        val s = steps[at]
        StepPage(
          s, VoiceSetup.offered(s, settings), byKey, keys, installer, enabled, ::value, ::set,
          typed = typed, onType = { name, v -> typed = if (v.isEmpty()) typed - name else typed + (name to v) },
          samples = samples,
        )
      }
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 2.dp) {
      Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (step > 0) OutlinedButton(onClick = { step-- }, enabled = !busy, modifier = Modifier.testTag("voice-back")) { Text("Back") }
        Spacer(Modifier.weight(1f))
        if (busy) LoadingIndicator(Modifier.size(32.dp))
        val keyboard = LocalSoftwareKeyboardController.current
        if (reviewing) {
          val n = plan.settings.size + plan.keys.size
          Button(
            onClick = { keyboard?.hide(); onSave(plan.settings, plan.keys) { result -> edits = emptyMap(); typed = emptyMap(); step = 0; done = result } },
            enabled = enabled && !invalid && !plan.empty,
            modifier = Modifier.testTag("voice-save"),
          ) {
            Text((if (installer.proposes) "Propose" else "Save") + if (n == 0) "" else " $n change" + if (n == 1) "" else "s")
          }
        } else {
          Button(onClick = { keyboard?.hide(); step++ }, enabled = !busy, modifier = Modifier.testTag("voice-next")) {
            Text(if (step == steps.size - 1) "Review" else "Next")
          }
        }
      }
    }
  }
}

private fun stepTransition(forward: Boolean) =
  (androidx.compose.animation.slideInHorizontally { w -> if (forward) w / 4 else -w / 4 } + androidx.compose.animation.fadeIn()) togetherWith
    (androidx.compose.animation.slideOutHorizontally { w -> if (forward) -w / 4 else w / 4 } + androidx.compose.animation.fadeOut())

/** One step: its providers as cards, the picked one open with its own voice and key, then the step's shared settings. */
@Composable
private fun StepPage(
  step: VoiceStep,
  providers: List<VoiceProvider>,
  byKey: Map<String, VoiceSetting>,
  keys: List<HermesKey>,
  installer: InstallerInfo,
  enabled: Boolean,
  value: (String) -> String,
  set: (String, String) -> Unit,
  typed: Map<String, String>,
  onType: (String, String) -> Unit,
  samples: VoiceSamples? = null,
) {
  val picked = value(step.setting)
  LazyColumn(
    contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
    modifier = Modifier.fillMaxSize().testTag("voice-step-${step.id}"),
  ) {
    items(providers, key = { it.id }) { p ->
      ProviderCard(
        p, selected = p.id == picked, current = p.id == byKey[step.setting]?.current, enabled = enabled,
        hasKey = VoiceSetup.hasKey(p, keys), newKey = VoiceSetup.keyToSet(p, keys)?.let { typed[it]?.isNotBlank() } == true,
        onPick = { set(step.setting, p.id) },
      ) {
        val calls = step.id == VoiceSetup.CALL.id
        p.voice?.let { byKey[it] }?.let { s ->
          VoiceField(s, value(s.key), enabled, label = if (calls) "Voice on calls" else "Hermes' voice") { set(s.key, it) }
          // Speaking: the voice picked for calls, when this provider has it too.
          if (!calls) VoiceSetup.callVoice(p.id, value)?.takeIf { it != value(s.key).trim() && (s.suggest.isEmpty() || it in s.suggest) }?.let { same ->
            androidx.compose.material3.AssistChip(
              onClick = { set(s.key, same) },
              enabled = enabled,
              label = { Text("Same as calls: $same") },
              modifier = Modifier.testTag("voice-same-as-calls"),
            )
          }
        }
        // Hermes speaks with the keys it already has: one typed here and not yet saved isn't one of them.
        if ((calls || step.id == VoiceSetup.SPEAK.id) && samples != null && p.voice != null) {
          val setting = byKey[p.voice]
          val typed = value(p.voice).trim()
          // A live engine with no voice set uses its own default, not the speech one.
          val voice = typed.ifEmpty { if (calls) setting?.default.orEmpty() else "" }
          val how = if (voice.isEmpty()) (p.sampleAs ?: p.id) to "" else VoiceSetup.sample(p, voice, byKey)
          when {
            how != null -> SampleButton(
              samples, how.first, how.second.ifEmpty { null },
              enabled && (typed.isEmpty() || setting?.let { acceptable(it, typed) } != false),
            )
            else -> Text(
              "$voice can only be heard on a call.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.testTag("voice-sample-call-only"),
            )
          }
        }
        VoiceSetup.keyToSet(p, keys)?.let { name ->
          if (installer.keys) {
            KeyField(name, keys.firstOrNull { it.name in p.keys && it.set }, typed[name].orEmpty(), enabled, p.alsoSignIn) { onType(name, it) }
          } else if (!VoiceSetup.hasKey(p, keys)) {
            Text("This bridge can't take keys: set $name on Hermes' side.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
        }
      }
    }
    step.shared.mapNotNull { byKey[it] }.forEach { s ->
      item(key = s.key) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
          Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(s.label, style = MaterialTheme.typography.titleMedium)
            VoiceField(s, value(s.key), enabled) { set(s.key, it) }
          }
        }
      }
    }
  }
}

@Composable
private fun ProviderCard(
  p: VoiceProvider,
  selected: Boolean,
  current: Boolean,
  enabled: Boolean,
  hasKey: Boolean,
  newKey: Boolean,
  onPick: () -> Unit,
  open: @Composable () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  Surface(
    color = if (selected) colors.secondaryContainer else colors.surfaceContainer,
    shape = MaterialTheme.shapes.large,
    border = if (selected) BorderStroke(2.dp, colors.primary) else null,
    modifier = Modifier.fillMaxWidth().selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onPick).testTag("voice-provider-${p.id}"),
  ) {
    Column(Modifier.padding(start = 8.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)) {
      Row(verticalAlignment = Alignment.Top) {
        RadioButton(selected = selected, onClick = null, enabled = enabled, modifier = Modifier.padding(8.dp))
        Column(Modifier.weight(1f).padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(p.label, style = MaterialTheme.typography.titleMedium)
            if (current) Text("Current", style = MaterialTheme.typography.labelMedium, color = colors.primary)
          }
          Text(p.about, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
          if (p.keys.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
              val ok = hasKey || newKey
              Icon(
                painterResource(if (ok) R.drawable.ic_check_circle else R.drawable.ic_key),
                null, Modifier.size(16.dp), tint = if (ok) colors.primary else colors.onSurfaceVariant,
              )
              Text(
                when {
                  newKey -> "New key"
                  hasKey -> "Key set"
                  else -> "Needs a key"
                },
                style = MaterialTheme.typography.labelMedium, color = if (ok) colors.primary else colors.onSurfaceVariant,
              )
            }
          }
        }
      }
      AnimatedVisibility(selected) {
        Column(Modifier.padding(start = 16.dp, top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { open() }
      }
    }
  }
}

/** A voice, typed with suggestions, or a language code. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceField(s: VoiceSetting, value: String, enabled: Boolean, label: String = "Voice", onChange: (String) -> Unit) {
  OutlinedTextField(
    value = value,
    onValueChange = onChange,
    enabled = enabled,
    singleLine = true,
    isError = value.isNotEmpty() && !acceptable(s, value.trim()),
    label = { Text(if (s.language) "Language you speak (code)" else label) },
    supportingText = if (s.default.isNotEmpty()) ({ Text("Hermes' default: ${s.default}") }) else null,
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
    modifier = Modifier.fillMaxWidth().testTag("voice-field-${s.key}"),
  )
  // Long lists (Gemini has 30) show their first few until asked for the rest.
  var all by remember(s.key) { mutableStateOf(false) }
  val shown = if (all || s.suggest.size <= FEW) s.suggest else s.suggest.take(FEW)
  if (s.suggest.isNotEmpty()) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      shown.forEach { v ->
        FilterChip(
          selected = v == value,
          onClick = { onChange(v) },
          enabled = enabled,
          label = { Text(v) },
          border = FilterChipDefaults.filterChipBorder(enabled = enabled, selected = v == value, borderColor = MaterialTheme.colorScheme.outline),
          // On a picked card (secondaryContainer), primary's colour stands out.
          colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
          ),
        )
      }
      if (shown.size < s.suggest.size) {
        androidx.compose.material3.AssistChip(
          onClick = { all = true },
          label = { Text("${s.suggest.size - shown.size} more") },
          modifier = Modifier.testTag("voice-more-${s.key}"),
        )
      }
    }
  }
  s.more?.let { url ->
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    TextButton(onClick = { runCatching { uri.openUri(url) } }, modifier = Modifier.testTag("voice-list-${s.key}")) {
      Text(if (s.suggest.isEmpty()) "Find a voice on the provider's site" else "Every voice, on the provider's site")
      Spacer(Modifier.size(6.dp))
      Icon(painterResource(R.drawable.ic_open_in_new), null, Modifier.size(16.dp))
    }
  }
}

private const val FEW = 10

/**
 * A provider's key, hidden as it's typed, with the fingerprint of what's typed. A key Hermes has
 * already is a line with its fingerprint, and a field only if the user asks to replace it.
 */
@Composable
private fun KeyField(name: String, set: HermesKey?, value: String, enabled: Boolean, alsoSignIn: String?, onChange: (String) -> Unit) {
  var replacing by remember(name) { mutableStateOf(value.isNotEmpty()) }
  if (set != null && !replacing) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().testTag("voice-key-set-$name")) {
      Icon(painterResource(R.drawable.ic_check_circle), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
      Spacer(Modifier.size(8.dp))
      Column(Modifier.weight(1f)) {
        Text("${ApiKeyNames.label(set.name)} is set", style = MaterialTheme.typography.bodyMedium)
        Text(set.fingerprint ?: "fingerprint unknown", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      TextButton(onClick = { replacing = true }, enabled = enabled, modifier = Modifier.testTag("voice-key-replace-$name")) { Text("Replace") }
    }
    return
  }
  val typed = value.trim()
  OutlinedTextField(
    value = value,
    onValueChange = onChange,
    enabled = enabled,
    singleLine = true,
    label = { Text(ApiKeyNames.label(name)) },
    placeholder = if (set != null) ({ Text("Set; type a new one to replace it") }) else null,
    supportingText = {
      Text(
        when {
          typed.isNotEmpty() -> "Fingerprint ${KeyFingerprint.of(typed)}"
          set != null -> "Set (${set.name}) · ${set.fingerprint ?: "fingerprint unknown"}"
          alsoSignIn != null -> "Not set, $alsoSignIn"
          else -> "Not set"
        },
        fontFamily = FontFamily.Monospace,
      )
    },
    visualTransformation = PasswordVisualTransformation(),
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
    modifier = Modifier.fillMaxWidth().testTag("voice-key-$name"),
  )
}

/** What the setup comes to, a step to a card, each with a way back to change it. */
@Composable
private fun Review(
  steps: List<VoiceStep>,
  settings: List<VoiceSetting>,
  keys: List<HermesKey>,
  plan: VoicePlan,
  value: (String) -> String,
  installer: InstallerInfo,
  onEdit: (Int) -> Unit,
) {
  val byKey = settings.associateBy { it.key }
  LazyColumn(
    contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
    modifier = Modifier.fillMaxSize().testTag("voice-review"),
  ) {
    steps.forEachIndexed { i, s ->
      val p = VoiceSetup.offered(s, settings).firstOrNull { it.id == value(s.setting) }
      item(key = s.id) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
          Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Text(s.title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
              TextButton(onClick = { onEdit(i) }, modifier = Modifier.testTag("voice-edit-${s.id}")) { Text("Change") }
            }
            Text(p?.label ?: value(s.setting), style = MaterialTheme.typography.titleMedium)
            val lines = buildList {
              (listOfNotNull(p?.voice) + s.shared).mapNotNull { byKey[it] }.forEach { v -> add("${if (v.language) "Language" else "Voice"}: ${value(v.key).ifEmpty { "Hermes' default" }}") }
              p?.let { VoiceSetup.keyToSet(it, keys) }?.let { name ->
                when {
                  name in plan.keys -> add("New key, fingerprint ${KeyFingerprint.of(plan.keys.getValue(name))}")
                  p.keys.isNotEmpty() && VoiceSetup.hasKey(p, keys) -> add("Key set")
                }
              }
            }
            lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
          }
        }
      }
    }
    plan.missing.forEach { (p, name) ->
      item(key = "missing-${p.id}-$name") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 4.dp).testTag("voice-missing-$name")) {
          Icon(painterResource(R.drawable.ic_info), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
          Text(
            "${p.label} has no key: until it has one${p.alsoSignIn?.let { s -> " ($s)" }.orEmpty()}, Hermes can't use it.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
          )
        }
      }
    }
    item(key = "how") {
      Text(
        when {
          plan.empty -> "Nothing to change yet: go back and pick something new."
          installer.proposes -> "It goes for review as one pull request, keys encrypted by the bridge; Hermes uses it once that's merged."
          plan.keys.isNotEmpty() -> "Hermes keeps it in its settings. A new key works from Hermes' next restart."
          else -> "Hermes keeps it in its settings, and uses it from its next call."
        } + if (plan.empty) "" else " Asks for biometrics.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 8.dp, end = 4.dp).fillMaxWidth(),
      )
    }
  }
}

/** Plays [provider]'s [voice] saying a short line, or stops it; why not, if Hermes couldn't. */
@Composable
private fun SampleButton(samples: VoiceSamples, provider: String, voice: String?, enabled: Boolean) {
  val key = SampleState.key(provider, voice)
  val state = samples.state
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    when {
      state.loading == key -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        LoadingIndicator(Modifier.size(32.dp))
        Text("Hermes is saying it…", style = MaterialTheme.typography.bodyMedium)
      }
      state.playing == key -> OutlinedButton(onClick = samples.onStop, modifier = Modifier.testTag("voice-sample-stop")) {
        Icon(painterResource(R.drawable.ic_stop_filled), null, Modifier.size(18.dp))
        Spacer(Modifier.size(8.dp))
        Text("Stop")
      }
      else -> OutlinedButton(onClick = { samples.onPlay(provider, voice) }, enabled = enabled, modifier = Modifier.testTag("voice-sample-$provider")) {
        Icon(painterResource(R.drawable.ic_volume_up), null, Modifier.size(18.dp))
        Spacer(Modifier.size(8.dp))
        Text(if (voice != null) "Hear $voice" else "Hear it")
      }
    }
    // Hermes asks the provider for each new sample, on your account; one heard before plays from the phone.
    VoiceSetup.paidBy(provider)?.let { who ->
      Text(
        "Each new sample uses a little of your $who credit. Ones you've heard play again from this phone, free.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("voice-sample-cost"),
      )
    }
    state.error?.takeIf { it.first == key }?.let { (_, why) ->
      io.github.rashkash103.hermes.ui.components.ErrorNote(why, style = MaterialTheme.typography.bodySmall, tag = "voice-sample-error")
    }
  }
}

/** The setup's last screen: what was saved, or the pull request it opened for review. */
@Composable
private fun Finished(done: VoiceDone, onClose: () -> Unit) {
  val uri = androidx.compose.ui.platform.LocalUriHandler.current
  Column(
    Modifier.fillMaxSize().padding(32.dp).testTag("voice-finished"),
    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Surface(shape = MaterialShapes.Cookie9Sided.toShape(), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(96.dp)) {
      Box(contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.ic_check_circle), null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
      }
    }
    Text(if (done.proposed) "Proposed" else "Saved", style = MaterialTheme.typography.headlineMedium)
    Text(
      when {
        done.proposed -> "Your changes are in a pull request on Hermes' config. Hermes picks them up once it's merged" +
          (if (done.keys) " and Hermes restarts." else ".")
        done.keys -> "Hermes uses the new settings from its next call, and the new key from its next restart."
        else -> "Hermes uses them from its next call."
      },
      style = MaterialTheme.typography.bodyLarge,
      textAlign = androidx.compose.ui.text.style.TextAlign.Center,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    // As on every finished page: the proposal to review is the main button, then the way out.
    done.urls.forEachIndexed { i, url ->
      Button(onClick = { runCatching { uri.openUri(url) } }, modifier = Modifier.fillMaxWidth().testTag("voice-finished-pr")) {
        Icon(painterResource(R.drawable.ic_open_in_new), null, Modifier.size(18.dp))
        Spacer(Modifier.size(8.dp))
        Text(if (done.urls.size > 1) "Review proposal ${i + 1}" else "Review the proposal")
      }
    }
    if (done.urls.isEmpty()) {
      Button(onClick = onClose, modifier = Modifier.fillMaxWidth().testTag("voice-finished-done")) { Text("Done") }
    } else {
      OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth().testTag("voice-finished-done")) { Text("Done") }
    }
  }
}
