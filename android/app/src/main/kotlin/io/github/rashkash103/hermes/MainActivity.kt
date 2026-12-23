package io.github.rashkash103.hermes

import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.CompositionLocalProvider
import io.github.rashkash103.hermes.data.ThinkingStyle
import io.github.rashkash103.hermes.ui.thread.LocalThinkingStyle
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dagger.hilt.android.AndroidEntryPoint
import io.github.rashkash103.hermes.core.auth.SignInManager
import io.github.rashkash103.hermes.core.signing.BiometricGate
import io.github.rashkash103.hermes.push.Notifier
import io.github.rashkash103.hermes.data.GlobalEvents
import io.github.rashkash103.hermes.data.SettingsStore
import io.github.rashkash103.hermes.capture.NewThreadTile
import io.github.rashkash103.hermes.data.Shared
import io.github.rashkash103.hermes.data.SharedText
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.graphics.Color
import androidx.core.graphics.toColorInt
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import javax.inject.Inject
import io.github.rashkash103.hermes.ui.AppViewModel
import io.github.rashkash103.hermes.ui.HermesAppContent
import io.github.rashkash103.hermes.ui.theme.HermesTheme

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
  private val appViewModel: AppViewModel by viewModels()

  @Inject lateinit var signIn: SignInManager

  /** Created before the first connection so it sees gateway.ready (Hermes' skin) and every broadcast after. */
  @Inject lateinit var globalEvents: GlobalEvents

  @Inject lateinit var settings: SettingsStore

  @Inject lateinit var readAloud: io.github.rashkash103.hermes.data.ReadAloud

  /** Asks for biometrics before an approval is signed; registered before the activity starts. */
  @Inject lateinit var biometricGate: BiometricGate

  /** Answers Hermes' requests to use this phone; created early so it declares the phone on the first connection. */
  @Inject lateinit var phoneDevice: io.github.rashkash103.hermes.data.PhoneDevice
  @Inject lateinit var phoneTools: io.github.rashkash103.hermes.data.PhoneTools

  /** A `hermesbridge://pair` link the app was opened with. */
  private var pairingLink by mutableStateOf<String?>(null)

  /** A thread a notification asked to open. */
  private var openSession by mutableStateOf<String?>(null)

  /** Text and files shared from another app, waiting to become a new thread. */
  private var shared by mutableStateOf<Shared?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    biometricGate.attach(this)
    if (savedInstanceState == null) {
      pairingLink = pairingLinkOf(intent)
      openSession = sessionOf(intent)
      shared = sharedOf(intent)
      deliverSignInRedirect(intent)
      offerShortcut()
    }
    setContent {
      val useHermesColors by settings.useHermesColors.collectAsStateWithLifecycle(initialValue = false)
      val global by globalEvents.state.collectAsStateWithLifecycle()
      val thinking by settings.thinkingStyle.collectAsStateWithLifecycle(initialValue = ThinkingStyle())
      val dark = isSystemInDarkTheme()
      val seed = global.skin?.takeIf { useHermesColors }?.accent(dark)?.let { Color(it.toColorInt()) }
      HermesTheme(darkTheme = dark, seed = seed) {
        CompositionLocalProvider(LocalThinkingStyle provides thinking, io.github.rashkash103.hermes.ui.components.LocalReadAloud provides readAloud) {
          HermesAppContent(appViewModel, pairingLink, openSession, onOpened = { openSession = null }, shared = shared, onShared = { shared = null })
          io.github.rashkash103.hermes.ui.device.PhoneDeviceAsks(phoneDevice, biometricGate)
          io.github.rashkash103.hermes.ui.device.PhoneToolAsks(phoneTools, biometricGate)
        }
      }
    }
  }

  override fun onDestroy() {
    biometricGate.detach(this)
    super.onDestroy()
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    pairingLinkOf(intent)?.let { pairingLink = it }
    sessionOf(intent)?.let { openSession = it }
    sharedOf(intent)?.let { shared = it }
    deliverSignInRedirect(intent)
  }

  private fun deliverSignInRedirect(intent: Intent?) {
    val uri = intent?.data ?: return
    if (uri.scheme == "io.github.rashkash103.hermes" && uri.path == "/oauth2redirect") {
      signIn.deliverRedirect(uri.toString())
    }
  }

  override fun onStart() {
    super.onStart()
    appViewModel.onVisible()
  }

  override fun onStop() {
    super.onStop()
    // Push takes over while the app is in the background.
    if (!isChangingConfigurations) {
      appViewModel.onHidden()
      // What the user just did in the app shows on the home screen.
      lifecycleScope.launch {
        io.github.rashkash103.hermes.widget.WidgetRefresh.now(applicationContext)
        io.github.rashkash103.hermes.widget.HermesWidget.offerPreview(applicationContext)
      }
    }
  }

  private fun sessionOf(intent: Intent?): String? =
    intent?.takeIf { it.action == Notifier.ACTION_OPEN_THREAD }?.getStringExtra(Notifier.EXTRA_SESSION_ID)

  /** Long-press the app icon: New thread. */
  private fun offerShortcut() {
    val shortcuts = getSystemService(android.content.pm.ShortcutManager::class.java) ?: return
    val shortcut = android.content.pm.ShortcutInfo.Builder(this, "new_thread")
      .setShortLabel(getString(R.string.new_thread))
      .setIcon(android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_shortcut_new_thread))
      .setIntent(NewThreadTile.newThreadIntent(this))
      .setRank(0)
      .build()
    val temporary = android.content.pm.ShortcutInfo.Builder(this, "temporary_thread")
      .setShortLabel(getString(R.string.temporary_thread))
      .setLongLabel(getString(R.string.temporary_thread_long))
      .setIcon(android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_shortcut_temporary_thread))
      .setIntent(NewThreadTile.temporaryThreadIntent(this))
      .setRank(1)
      .build()
    runCatching { shortcuts.dynamicShortcuts = listOf(shortcut, temporary) }
  }

  private fun sharedOf(intent: Intent?): Shared? = intent?.let {
    // The tile and the shortcut: a new, empty thread.
    if (it.action == NewThreadTile.ACTION_NEW_THREAD) return@let Shared(null, emptyList())
    if (it.action == NewThreadTile.ACTION_NEW_VOICE_THREAD) return@let Shared(null, emptyList(), dictate = true)
    if (it.action == NewThreadTile.ACTION_NEW_TEMPORARY_THREAD) {
      // So the launcher ranks the shortcut by use.
      runCatching { getSystemService(android.content.pm.ShortcutManager::class.java)?.reportShortcutUsed("temporary_thread") }
      return@let Shared(null, emptyList(), temporary = true)
    }
    // The phone's assistant: listening, unless Android asked for the keyboard (a hardware key, say).
    if (it.action == Intent.ACTION_ASSIST) return@let Shared(null, emptyList(), dictate = !it.getBooleanExtra(Intent.EXTRA_ASSIST_INPUT_HINT_KEYBOARD, false))
    val streams = when (it.action) {
      Intent.ACTION_SEND -> listOfNotNull(it.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java))
      Intent.ACTION_SEND_MULTIPLE -> it.getParcelableArrayListExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java).orEmpty()
      else -> emptyList()
    }
    SharedText.selected(it.action, it.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT))
      ?: SharedText.of(it.action, it.getCharSequenceExtra(Intent.EXTRA_SUBJECT), it.getCharSequenceExtra(Intent.EXTRA_TEXT), streams.map(android.net.Uri::toString))
  }

  private fun pairingLinkOf(intent: Intent?): String? =
    intent?.data?.takeIf { it.scheme == "hermesbridge" }?.toString()
}
