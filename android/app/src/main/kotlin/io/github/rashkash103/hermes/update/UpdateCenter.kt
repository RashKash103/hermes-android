package io.github.rashkash103.hermes.update

import io.github.rashkash103.hermes.core.bridge.BridgeApi
import io.github.rashkash103.hermes.data.AppRelease
import io.github.rashkash103.hermes.data.BridgeBehind
import io.github.rashkash103.hermes.data.BridgeFeatures
import io.github.rashkash103.hermes.data.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Downloading an update: how far, or why it stopped. */
sealed interface UpdateDownload {
  data object Idle : UpdateDownload
  data class Running(val progress: Float) : UpdateDownload
  data class Failed(val reason: String) : UpdateDownload
  /** Android won't let this app install until the user allows it. */
  data object NeedsPermission : UpdateDownload
}

/** What there is to say about updates: the bridge is behind this app, or a newer app is out. */
data class UpdateState(
  val behind: BridgeBehind? = null,
  val release: AppRelease? = null,
  val download: UpdateDownload = UpdateDownload.Idle,
  /** The same, less what the user put away. */
  val showBehind: Boolean = false,
  val showRelease: Boolean = false,
)

class UpdateCenter(
  private val updater: AppUpdater?,
  private val bridge: BridgeApi,
  private val settings: SettingsStore,
  private val scope: CoroutineScope,
  private val appVersion: String,
) {
  private val raw = MutableStateFlow(UpdateState())

  val state: StateFlow<UpdateState> get() = shown
  private val shown = MutableStateFlow(UpdateState())

  init {
    scope.launch {
      combine(raw, settings.dismissedBridge, settings.dismissedRelease) { s, b, r ->
        s.copy(
          showBehind = s.behind != null && s.behind.bridge.toString() != b?.removePrefix("v"),
          showRelease = s.release != null && s.release.version.toString() != r,
        )
      }.collect { shown.value = it }
    }
  }

  /** Asks the bridge its version (on each connect: it may have updated meanwhile). */
  fun checkBridge() {
    scope.launch {
      val creds = settings.currentCredentials() ?: return@launch
      val version = try {
        bridge.about(creds)
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        return@launch
      }
      raw.update { it.copy(behind = BridgeFeatures.behind(version, appVersion)) }
    }
  }

  /** Asks GitHub for a newer app, unless the user turned that off; the release, if there is one. */
  suspend fun checkApp(): AppRelease? {
    val updater = updater ?: return null
    if (!settings.checkUpdates.first()) return null.also { raw.update { it.copy(release = null) } }
    val release = updater.latest()
    raw.update { it.copy(release = release) }
    return release
  }

  /** [checkApp] in the background, its errors ignored: a quiet look, e.g. when the app opens. */
  fun lookForApp() {
    scope.launch { runCatching { checkApp() }.onFailure { if (it is CancellationException) throw it } }
  }

  private var job: Job? = null

  /** Downloads the release, checks it and hands it to Android's installer. */
  fun install() {
    val updater = updater ?: return
    val release = raw.value.release ?: return
    if (job?.isActive == true) return
    if (!updater.canInstall()) {
      raw.update { it.copy(download = UpdateDownload.NeedsPermission) }
      return
    }
    InstallResult.clear()
    job = scope.launch {
      raw.update { it.copy(download = UpdateDownload.Running(0f)) }
      try {
        val apk = updater.download(release) { p -> raw.update { it.copy(download = UpdateDownload.Running(p)) } }
        updater.install(apk)
        raw.update { it.copy(download = UpdateDownload.Idle) }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        raw.update { it.copy(download = UpdateDownload.Failed(e.message ?: "The download failed.")) }
      }
    }
  }

  /** Where Android lets this app install updates. */
  fun allowIntent() = updater?.allowIntent()

  fun dismissBehind() {
    val b = raw.value.behind ?: return
    scope.launch { settings.dismissBridge(b.bridge.toString()) }
  }

  fun dismissRelease() {
    val r = raw.value.release ?: return
    scope.launch { settings.dismissRelease(r.version.toString()) }
  }

  fun clearDownload() = raw.update { it.copy(download = UpdateDownload.Idle) }
}
