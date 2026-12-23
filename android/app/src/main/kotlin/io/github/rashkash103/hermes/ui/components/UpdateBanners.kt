package io.github.rashkash103.hermes.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import io.github.rashkash103.hermes.data.AppRelease
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.BridgeBehind
import io.github.rashkash103.hermes.update.InstallResult
import io.github.rashkash103.hermes.update.UpdateCenter
import io.github.rashkash103.hermes.update.UpdateDownload
import io.github.rashkash103.hermes.update.UpdateState
import javax.inject.Inject

@HiltViewModel
class UpdatesViewModel @Inject constructor(val center: UpdateCenter) : ViewModel()

/** The update banners, wired to the app's [UpdateCenter]. */
@Composable
fun UpdateBannersRoute(viewModel: UpdatesViewModel = hiltViewModel()) {
  val state by viewModel.center.state.collectAsStateWithLifecycle()
  val failed by InstallResult.failed.collectAsStateWithLifecycle()
  val context = LocalContext.current
  UpdateBanners(
    state = failed?.let { state.copy(download = UpdateDownload.Failed(it)) } ?: state,
    onUpdate = {
      InstallResult.clear()
      viewModel.center.install()
    },
    onAllow = {
      viewModel.center.clearDownload()
      viewModel.center.allowIntent()?.let { runCatching { context.startActivity(it) } }
    },
    onDismissRelease = {
      InstallResult.clear()
      viewModel.center.clearDownload()
      viewModel.center.dismissRelease()
    },
    onDismissBehind = viewModel.center::dismissBehind,
  )
}

/** What waits on the bridge, in a line: the first few, then how many more. */
internal fun behindText(b: BridgeBehind): String {
  val first = b.missing.take(3).joinToString(", ")
  val more = b.missing.size - 3
  return "Your bridge is on ${b.bridge}, older than this app (${b.app})." +
    if (b.missing.isEmpty()) " Update it to match." else " Until it's updated, these won't work: $first" + (if (more > 0) ", and $more more." else ".")
}

/**
 * A newer app on GitHub, with Update (and its download's progress), and a bridge older than this
 * app, with what waits on it. Each can be put away.
 */
@Composable
fun UpdateBanners(
  state: UpdateState,
  onUpdate: () -> Unit,
  onAllow: () -> Unit,
  onDismissRelease: () -> Unit,
  onDismissBehind: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  var reading by rememberSaveable { mutableStateOf(false) }
  if (reading) state.release?.let { WhatsNew(it, onUpdate = { reading = false; onUpdate() }, onDismiss = { reading = false }) }
  Column(modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
    val release = state.release
    val download = state.download
    UpdateBanner(
      visible = state.showRelease && release != null,
      icon = R.drawable.ic_download,
      text = when (download) {
        is UpdateDownload.Running -> "Downloading Hermes ${release?.version}…"
        is UpdateDownload.Failed -> download.reason
        UpdateDownload.NeedsPermission -> "Allow this app to install updates, then tap Update again."
        UpdateDownload.Idle -> "Hermes ${release?.version} is out."
      },
      container = if (download is UpdateDownload.Failed) colors.errorContainer else colors.secondaryContainer,
      content = if (download is UpdateDownload.Failed) colors.onErrorContainer else colors.onSecondaryContainer,
      action = when (download) {
        is UpdateDownload.Running -> null
        UpdateDownload.NeedsPermission -> "Allow" to onAllow
        is UpdateDownload.Failed -> "Try again" to onUpdate
        // The release's notes first, when it has some; Update is in them.
        UpdateDownload.Idle -> if (release?.notes.isNullOrBlank()) "Update" to onUpdate else "What's new" to { reading = true }
      },
      progress = (download as? UpdateDownload.Running)?.progress,
      onDismiss = onDismissRelease.takeIf { download !is UpdateDownload.Running },
      tag = "banner-update",
    )
    val behind = state.behind
    UpdateBanner(
      visible = state.showBehind && behind != null,
      icon = R.drawable.ic_info,
      text = behind?.let(::behindText).orEmpty(),
      container = colors.surfaceContainerHigh,
      content = colors.onSurface,
      action = null,
      progress = null,
      onDismiss = onDismissBehind,
      tag = "banner-bridge-behind",
    )
  }
}

@Composable
private fun UpdateBanner(
  visible: Boolean,
  icon: Int,
  text: String,
  container: Color,
  content: Color,
  action: Pair<String, () -> Unit>?,
  progress: Float?,
  onDismiss: (() -> Unit)?,
  tag: String,
) {
  AnimatedVisibility(visible, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
    Surface(color = container, contentColor = content, modifier = Modifier.fillMaxWidth().testTag(tag)) {
      Column {
        Row(
          Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp).padding(vertical = if (onDismiss == null && action == null) 8.dp else 0.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Icon(painterResource(icon), null, Modifier.size(20.dp))
          Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
          action?.let { (label, run) -> TextButton(onClick = run, modifier = Modifier.testTag("$tag-action")) { Text(label) } }
          if (onDismiss != null) IconButton(onClick = onDismiss, modifier = Modifier.testTag("$tag-dismiss")) { Icon(painterResource(R.drawable.ic_close), "Dismiss") }
        }
        progress?.let { p -> LinearWavyProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) }
      }
    }
  }
}

/** What [release] changed, as its notes say, with Update. */
@Composable
fun WhatsNew(release: AppRelease, onUpdate: () -> Unit, onDismiss: () -> Unit) {
  androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.testTag("whats-new")) {
    WhatsNewContent(release, onUpdate, onDismiss)
  }
}

@Composable
internal fun WhatsNewContent(release: AppRelease, onUpdate: () -> Unit, onDismiss: () -> Unit) {
  run {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
      Text("What's new in Hermes ${release.version}", style = MaterialTheme.typography.headlineSmall)
      Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
        com.mikepenz.markdown.m3.Markdown(
          com.mikepenz.markdown.model.rememberMarkdownState(release.notes.trim(), immediate = true),
          modifier = Modifier.fillMaxWidth(),
        )
      }
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)) {
        TextButton(onClick = onDismiss) { Text("Not now") }
        androidx.compose.material3.Button(onClick = onUpdate, modifier = Modifier.testTag("whats-new-update")) { Text("Update") }
      }
    }
  }
}
