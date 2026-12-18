package io.github.rashkash103.hermes.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.GlobalEvents
import io.github.rashkash103.hermes.data.HermesSkin
import io.github.rashkash103.hermes.data.SettingsStore
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsUiState(val useHermesColors: Boolean = false, val skin: HermesSkin? = null, val bridgeUrl: String? = null)

@HiltViewModel
class SettingsViewModel @Inject constructor(private val settings: SettingsStore, global: GlobalEvents) : ViewModel() {
  val state: StateFlow<SettingsUiState> =
    combine(settings.useHermesColors, global.state, settings.credentials) { on, g, creds -> SettingsUiState(on, g.skin, creds?.bridgeUrl) }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

  fun setUseHermesColors(on: Boolean) {
    viewModelScope.launch { settings.setUseHermesColors(on) }
  }
}

@Composable
fun SettingsRoute(onBack: () -> Unit, onUnpair: () -> Unit, viewModel: SettingsViewModel = hiltViewModel()) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  SettingsScreen(state, onBack, viewModel::setUseHermesColors, onUnpair)
}

@Composable
fun SettingsScreen(state: SettingsUiState, onBack: () -> Unit, onUseHermesColors: (Boolean) -> Unit, onUnpair: () -> Unit) {
  val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
  Scaffold(
    modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    topBar = {
      LargeFlexibleTopAppBar(
        title = { Text("Settings") },
        navigationIcon = {
          IconButton(onClick = onBack, modifier = Modifier.testTag("settings-back")) {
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
      SectionHeader("Appearance")
      val skin = state.skin
      SegmentedListItem(
        checked = state.useHermesColors && skin != null,
        onCheckedChange = onUseHermesColors,
        enabled = skin != null,
        shapes = ListItemDefaults.segmentedShapes(index = 0, count = 1),
        leadingContent = { SkinSwatch(skin) },
        supportingContent = {
          Text(
            when {
              skin == null -> "Connect to Hermes once to load its colours."
              else -> "Colours from Hermes' “${skin.name}” skin. Off uses your wallpaper's colours."
            },
          )
        },
        trailingContent = {
          Switch(checked = state.useHermesColors && skin != null, onCheckedChange = null, enabled = skin != null)
        },
        modifier = Modifier.testTag("settings-hermes-colors"),
      ) { Text("Use Hermes theme colours") }

      SectionHeader("Bridge")
      state.bridgeUrl?.let {
        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, bottom = 12.dp))
      }
      OutlinedButton(onClick = onUnpair, modifier = Modifier.testTag("settings-unpair")) { Text("Unpair this phone") }
    }
  }
}

@Composable
private fun SectionHeader(text: String) {
  Text(
    text,
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp).semantics { heading() },
  )
}

/** The skin's accents, light and dark, as two dots. */
@Composable
private fun SkinSwatch(skin: HermesSkin?) {
  Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
    listOf(false, true).forEach { dark ->
      val color = skin?.accent(dark)?.let { Color(it.toColorInt()) } ?: MaterialTheme.colorScheme.outlineVariant
      Box(Modifier.size(24.dp).clip(CircleShape).background(color))
    }
  }
}
