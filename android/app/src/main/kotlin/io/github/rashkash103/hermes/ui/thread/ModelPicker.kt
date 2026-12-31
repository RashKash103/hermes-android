package io.github.rashkash103.hermes.ui.thread

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.ModelChoice
import io.github.rashkash103.hermes.data.StarredModels
import io.github.rashkash103.hermes.data.ModelOptions
import io.github.rashkash103.hermes.data.ModelRoute
import io.github.rashkash103.hermes.data.ModelSwitch

/** A model's short name: provider-qualified ids ("openrouter/anthropic/x") show only their last part. */
internal fun modelLabel(id: String): String = id.substringAfterLast('/')

/** Hermes' reasoning levels (hermes_constants.VALID_REASONING_EFFORTS) in words. */
internal fun effortLabel(effort: String): String = when (effort.lowercase()) {
  "xhigh" -> "Extra high"
  "none", "" -> "Off"
  else -> effort.replaceFirstChar { it.uppercase() }
}

/** The current model, shown above the message box; tapping it opens the picker. */
@Composable
fun ModelPill(route: ModelRoute, busy: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
  Surface(
    onClick = onClick,
    enabled = enabled && !busy,
    shape = MaterialTheme.shapes.extraLarge,
    color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    modifier = modifier.testTag("model-pill"),
  ) {
    Row(
      Modifier.padding(start = 10.dp, end = 8.dp).height(32.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      if (busy) {
        LoadingIndicator(Modifier.size(18.dp))
      } else {
        Icon(painterResource(R.drawable.ic_network_intelligence), null, Modifier.size(18.dp))
      }
      Text(
        buildString {
          append(modelLabel(route.model))
          if (route.reasoningEffort.isNotBlank()) append(" · ").append(effortLabel(route.reasoningEffort))
        },
        style = MaterialTheme.typography.labelLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = 240.dp),
      )
      Icon(painterResource(R.drawable.ic_unfold_more), contentDescription = "Change model", Modifier.size(18.dp))
    }
  }
}

/** The models Hermes offers this thread, grouped by provider, plus the thinking level when the model has one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelSheet(
  options: ModelOptions,
  current: ModelRoute,
  onPick: (ModelChoice) -> Unit,
  onEffort: (String?) -> Unit,
  onDismiss: () -> Unit,
  starred: Set<String> = emptySet(),
  onStar: (ModelChoice) -> Unit = {},
  refreshing: Boolean = false,
  onRefresh: () -> Unit = {},
) {
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    ModelSheetContent(options, current, onPick, onEffort, starred, onStar, refreshing, onRefresh)
  }
}

@Composable
internal fun ModelSheetContent(
  options: ModelOptions,
  current: ModelRoute,
  onPick: (ModelChoice) -> Unit,
  onEffort: (String?) -> Unit,
  starred: Set<String> = emptySet(),
  onStar: (ModelChoice) -> Unit = {},
  refreshing: Boolean = false,
  onRefresh: () -> Unit = {},
) {
  val selected = options.find(current.model, current.provider)
  fun isCurrent(model: ModelChoice) = model.id == current.model && (current.provider.isEmpty() || model.provider == current.provider)
  // Starred models first, in the providers' order, as well as in their own group below.
  val favourites = options.providers.flatMap { it.models }.filter { StarredModels.key(it) in starred }
  LazyColumn(
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
    modifier = Modifier.navigationBarsPadding().testTag("model-sheet"),
  ) {
    item {
      androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(
          "Model for this thread",
          style = MaterialTheme.typography.titleLargeEmphasized,
          modifier = Modifier.weight(1f).padding(start = 8.dp, bottom = 4.dp),
        )
        // Hermes asks each provider again, custom endpoints' model lists included.
        if (refreshing) {
          androidx.compose.material3.LoadingIndicator(Modifier.size(40.dp).testTag("model-refreshing"))
        } else {
          androidx.compose.material3.IconButton(onClick = onRefresh, modifier = Modifier.testTag("model-refresh")) {
            androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(io.github.rashkash103.hermes.R.drawable.ic_refresh), "Ask for models again")
          }
        }
      }
      Text(
        "Other threads and Hermes' settings stay as they are.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 8.dp, bottom = 8.dp),
      )
    }
    if (selected != null && selected.efforts.isNotEmpty()) {
      item { EffortRow(selected.efforts, current.reasoningEffort, onEffort) }
    }
    if (favourites.isNotEmpty()) {
      item(key = "starred") {
        Text(
          "Starred",
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.primary,
          modifier = Modifier.padding(start = 8.dp, top = 16.dp, bottom = 8.dp),
        )
      }
      itemsIndexed(favourites, key = { _, m -> "s-${m.provider}-${m.id}" }) { index, model ->
        val via = options.providers.firstOrNull { it.slug == model.provider }?.name
        ModelRow(model, isCurrent(model), index, favourites.size, starred = true, onStar = { onStar(model) }, tag = "starred-", via = via) {
          if (!isCurrent(model)) onPick(model)
        }
      }
    }
    options.providers.forEach { provider ->
      item(key = "p-${provider.slug}") {
        Text(
          provider.name,
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.primary,
          modifier = Modifier.padding(start = 8.dp, top = 16.dp, bottom = 8.dp),
        )
        provider.warning?.let {
          Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp, bottom = 8.dp),
          )
        }
      }
      itemsIndexed(provider.models, key = { _, m -> "m-${provider.slug}-${m.id}" }) { index, model ->
        val now = isCurrent(model)
        ModelRow(model, now, index, provider.models.size, starred = StarredModels.key(model) in starred, onStar = { onStar(model) }) {
          if (!now) onPick(model)
        }
      }
    }
  }
}

/** A segmented list row: the group's first and last rows get the large corners. */
@Composable
private fun ModelRow(
  model: ModelChoice,
  selected: Boolean,
  index: Int,
  count: Int,
  starred: Boolean = false,
  onStar: () -> Unit = {},
  tag: String = "",
  via: String? = null,
  onClick: () -> Unit,
) {
  val large = MaterialTheme.shapes.large
  val small = MaterialTheme.shapes.extraSmall
  val shape = when {
    count == 1 -> large
    index == 0 -> large.copy(bottomStart = small.bottomStart, bottomEnd = small.bottomEnd)
    index == count - 1 -> large.copy(topStart = small.topStart, topEnd = small.topEnd)
    else -> small
  }
  Surface(
    shape = shape,
    color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
    modifier = Modifier
      .fillMaxWidth()
      .padding(vertical = 1.dp)
      .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
      .testTag("${tag}model-${model.id}"),
  ) {
    ListItem(
      headlineContent = {
        Text(
          modelLabel(model.id),
          fontWeight = if (selected) FontWeight.SemiBold else null,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      },
      supportingContent = listOfNotNull(
        via,
        model.price,
        "Thinks".takeIf { model.reasoning },
      ).takeIf { it.isNotEmpty() }?.let { parts -> { Text(parts.joinToString(" · ")) } },
      trailingContent = {
        Row(verticalAlignment = Alignment.CenterVertically) {
          if (selected) Icon(painterResource(R.drawable.ic_check), contentDescription = "Current model")
          androidx.compose.material3.IconToggleButton(
            checked = starred,
            onCheckedChange = { onStar() },
            modifier = Modifier.testTag("${tag}star-${model.id}"),
          ) {
            Icon(
              painterResource(if (starred) R.drawable.ic_star_filled else R.drawable.ic_star),
              contentDescription = if (starred) "Unstar ${modelLabel(model.id)}" else "Star ${modelLabel(model.id)}",
              tint = if (starred) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      },
      colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
    )
  }
}

/** Connected toggle buttons for the reasoning level; "Default" hands it back to Hermes' config. */
@Composable
private fun EffortRow(efforts: List<String>, current: String, onEffort: (String?) -> Unit) {
  Column(Modifier.padding(top = 8.dp)) {
    Text(
      "Thinking",
      style = MaterialTheme.typography.labelLarge,
      color = MaterialTheme.colorScheme.primary,
      modifier = Modifier.padding(start = 8.dp, bottom = 8.dp),
    )
    val choices = listOf<String?>(null) + efforts
    Row(
      Modifier.horizontalScroll(rememberScrollState()).testTag("effort-row"),
      horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
      choices.forEachIndexed { i, effort ->
        val checked = if (effort == null) current.isBlank() else effort.equals(current, ignoreCase = true)
        ToggleButton(
          checked = checked,
          onCheckedChange = { if (!checked) onEffort(effort) },
          shapes = when (i) {
            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
            choices.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
          },
          modifier = Modifier.testTag("effort-${effort ?: "default"}"),
        ) {
          Text(effort?.let(::effortLabel) ?: "Default")
        }
      }
    }
    Spacer(Modifier.height(8.dp))
  }
}

/** Hermes' guard before a costly or sensitive switch. */
@Composable
fun ModelConfirmDialog(confirm: ModelSwitch.NeedsConfirmation, onConfirm: () -> Unit, onDismiss: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    icon = { Icon(painterResource(R.drawable.ic_network_intelligence), null) },
    title = { Text("Switch to ${modelLabel(confirm.model)}?") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (confirm.warnings.isEmpty()) {
          Text(confirm.message)
        } else {
          confirm.warnings.forEach { (title, message) ->
            Column {
              if (title.isNotBlank()) Text(title, style = MaterialTheme.typography.titleSmall)
              Text(message, style = MaterialTheme.typography.bodyMedium)
            }
          }
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onConfirm, modifier = Modifier.testTag("model-confirm")) { Text("Switch") }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    modifier = Modifier.testTag("model-confirm-dialog"),
  )
}
