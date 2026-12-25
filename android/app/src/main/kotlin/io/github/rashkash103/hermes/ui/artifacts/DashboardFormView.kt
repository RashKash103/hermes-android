package io.github.rashkash103.hermes.ui.artifacts

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.flow.flowOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.DashboardForms
import io.github.rashkash103.hermes.data.FormStatus
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Sends dashboard forms; null in previews, where a form shows but can't send. */
val LocalDashboardForms = staticCompositionLocalOf<DashboardForms?> { null }

/** The thread an open artifact belongs to, and how to go there when it isn't already on screen. */
data class ArtifactThread(val id: String, val open: (() -> Unit)? = null)

val LocalArtifactThread = androidx.compose.runtime.compositionLocalOf<ArtifactThread?> { null }

/** Opens a thread by id from wherever an artifact is open (the Library, say); null in previews. */
val LocalThreadOpener = staticCompositionLocalOf<((String) -> Unit)?> { null }

/**
 * What a form needs to know about the dashboard it's on. [thread] is where Hermes last showed it,
 * for a dashboard opened outside a thread (from the Library, or a pin made there).
 */
data class FormOrigin(val artifactId: String?, val title: String, val thread: String? = null, val refresh: () -> Unit)

/**
 * A form: a button that opens its fields, then a status panel for what was sent, which follows
 * Hermes until it's done and then shows its reply, while the dashboard refreshes.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun FormView(form: Dashboard.Form, origin: FormOrigin?, startOpen: Boolean = false) {
  val forms = LocalDashboardForms.current
  val thread = LocalArtifactThread.current
  var open by rememberSaveable { mutableStateOf(startOpen) }
  val values = remember { mutableStateMapOf<String, String>() }
  // The thread it's open in; else the one Hermes showed it in; else, for a kept dashboard, the one
  // its forms sent to before, or a new one (DashboardForms.threadFor).
  val target = thread?.id ?: origin?.thread
  val canSend = origin != null && (target != null || origin.artifactId != null)
  // What was sent lives in DashboardForms, not here: the dashboard is a lazy list, so this form
  // leaves composition when it scrolls away, and the dashboard may close while Hermes works.
  // A kept dashboard's form is the same wherever it's opened.
  val key = if (!canSend) null else "${origin.artifactId?.let { "artifact:$it" } ?: target}|${form.title}|${form.submit}"
  val status by remember(forms, key) { if (forms == null || key == null) flowOf(null) else forms.status(key) }.collectAsState(null)
  LaunchedEffect(forms, key, target) { if (forms != null && key != null) forms.followIfWorking(key, target, origin?.artifactId) }
  LaunchedEffect(status is FormStatus.Done) { if (status is FormStatus.Done) origin?.refresh?.invoke() }
  // Its answer shows here, so while it does, the thread counts as on screen: no push for it.
  val watched = target?.takeIf { status != null }
  if (forms != null && watched != null) {
    androidx.lifecycle.compose.LifecycleResumeEffect(watched) {
      val done = forms.onScreen(watched)
      onPauseOrDispose { done() }
    }
  }

  Column(Modifier.testTag("dashboard-form"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    AnimatedVisibility(!open) {
      FilledTonalButton(onClick = { open = true }, enabled = canSend, modifier = Modifier.testTag("form-open")) {
        Icon(painterResource(R.drawable.ic_add), null, Modifier.size(18.dp))
        Text(form.submit, Modifier.padding(start = 8.dp))
      }
    }
    if (!canSend) {
      Text("Open this from its thread to send the form.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    AnimatedVisibility(open) {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        form.fields.forEach { f -> FieldInput(f, values[f.key].orEmpty()) { values[f.key] = it } }
        val missing = form.fields.any { it.required && values[it.key].isNullOrBlank() }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Button(
            onClick = {
              val text = Dashboard.formMessage(form, origin!!.title, origin.artifactId, values.toMap())
              forms?.start(key!!, target, text, origin.artifactId)
              open = false
              values.clear()
            },
            enabled = canSend && forms != null && !missing && values.values.any { it.isNotBlank() },
            modifier = Modifier.testTag("form-send"),
          ) { Text(form.submit) }
          TextButton(onClick = { open = false }) { Text("Cancel") }
        }
        Text(
          if (target != null) "Goes to Hermes as your message in this dashboard's thread."
          else "Goes to Hermes as your message, in a thread for this dashboard.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
    status?.let { s ->
      StatusPanel(
        s,
        onOpenThread = thread?.open,
        onRetry = { key?.let { forms?.retry(it) } },
        onDismiss = { key?.let { forms?.dismiss(it) } },
      )
    }
  }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun FieldInput(f: Dashboard.Field, value: String, onChange: (String) -> Unit) {
  val label = f.label + if (f.required) " *" else ""
  when (f.type) {
    "select" -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        f.options.forEach { o -> FilterChip(selected = value == o, onClick = { onChange(if (value == o) "" else o) }, label = { Text(o) }) }
      }
    }
    "date" -> {
      var picking by remember { mutableStateOf(false) }
      OutlinedTextField(
        value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = { Text(f.placeholder ?: "YYYY-MM-DD") },
        singleLine = true,
        trailingIcon = { IconButton(onClick = { picking = true }) { Icon(painterResource(R.drawable.ic_calendar_month), "Pick a date") } },
        modifier = Modifier.fillMaxWidth(),
      )
      if (picking) {
        val initial = Dashboard.date(value)?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli()
        val state = rememberDatePickerState(initialSelectedDateMillis = initial)
        DatePickerDialog(
          onDismissRequest = { picking = false },
          confirmButton = {
            TextButton(onClick = {
              state.selectedDateMillis?.let { onChange(LocalDate.ofInstant(Instant.ofEpochMilli(it), ZoneOffset.UTC).toString()) }
              picking = false
            }) { Text("OK") }
          },
          dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
      }
    }
    else -> OutlinedTextField(
      value,
      onValueChange = onChange,
      label = { Text(label) },
      placeholder = f.placeholder?.let { { Text(it) } },
      singleLine = f.type != "longtext",
      minLines = if (f.type == "longtext") 3 else 1,
      keyboardOptions = KeyboardOptions(
        keyboardType = if (f.type == "number") KeyboardType.Decimal else KeyboardType.Text,
        imeAction = if (f.type == "longtext") androidx.compose.ui.text.input.ImeAction.Default else androidx.compose.ui.text.input.ImeAction.Done,
      ),
      modifier = Modifier.fillMaxWidth(),
    )
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun StatusPanel(s: FormStatus, onOpenThread: (() -> Unit)?, onRetry: () -> Unit, onDismiss: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  val tone = when (s) {
    is FormStatus.Failed -> toneColors(Dashboard.Tone.Bad)
    is FormStatus.Done -> toneColors(Dashboard.Tone.Good)
    is FormStatus.Working -> if (s.needsYou) toneColors(Dashboard.Tone.Warning) else ToneColors(colors.primary, colors.secondaryContainer, colors.onSecondaryContainer)
    FormStatus.Sending -> ToneColors(colors.primary, colors.secondaryContainer, colors.onSecondaryContainer)
  }
  Surface(color = tone.container, contentColor = tone.onContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().testTag("form-status")) {
    AnimatedContent(s, // Fade through: the old state leaves before the new one comes, so the two never overlap.
    transitionSpec = { fadeIn(tween(210, delayMillis = 90)) togetherWith fadeOut(tween(90)) }, contentKey = { it::class }, label = "status") { st ->
      Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          when (st) {
            FormStatus.Sending, is FormStatus.Working -> if (st is FormStatus.Working && st.needsYou) {
              Icon(painterResource(R.drawable.ic_warning), null, Modifier.size(24.dp))
            } else {
              LoadingIndicator(Modifier.size(28.dp))
            }
            is FormStatus.Done -> Icon(painterResource(R.drawable.ic_check_circle), null, Modifier.size(24.dp))
            is FormStatus.Failed -> Icon(painterResource(R.drawable.ic_error), null, Modifier.size(24.dp))
          }
          Text(
            when (st) {
              FormStatus.Sending -> "Sending to Hermes…"
              is FormStatus.Working -> if (st.needsYou) "Hermes needs you in the thread" else "Hermes is on it"
              is FormStatus.Done -> if (st.reply == null) "Sent. Check the thread for how it went." else "Done"
              is FormStatus.Failed -> "Couldn't send: ${st.why}"
            },
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
          )
          if (st is FormStatus.Done || st is FormStatus.Failed) {
            IconButton(onClick = onDismiss) { Icon(painterResource(R.drawable.ic_close), "Dismiss") }
          }
        }
        if (st is FormStatus.Done && st.reply != null) {
          // The whole reply, formatted as it would be in the thread.
          val type = MaterialTheme.typography
          com.mikepenz.markdown.m3.Markdown(
            com.mikepenz.markdown.model.rememberMarkdownState(st.reply, immediate = true),
            colors = com.mikepenz.markdown.m3.markdownColor(text = tone.onContainer),
            typography = com.mikepenz.markdown.m3.markdownTypography(
              h1 = type.titleMedium, h2 = type.titleSmall, h3 = type.titleSmall, h4 = type.labelLarge, h5 = type.labelLarge, h6 = type.labelLarge,
              text = type.bodyMedium, paragraph = type.bodyMedium, bullet = type.bodyMedium, list = type.bodyMedium, ordered = type.bodyMedium,
            ),
            modifier = Modifier.fillMaxWidth().testTag("form-reply"),
          )
        }
        // In the panel's own colour: primary would clash with amber, green and red.
        val onPanel = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = tone.onContainer)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          if (st is FormStatus.Failed) TextButton(onClick = onRetry, colors = onPanel) { Text("Try again") }
          val needsYou = st is FormStatus.Working && st.needsYou
          if (onOpenThread != null && (needsYou || st is FormStatus.Done)) TextButton(onClick = onOpenThread, colors = onPanel) { Text("Open thread") }
        }
      }
    }
  }
}
