package io.github.rashkash103.hermes.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rashkash103.hermes.ui.pairing.PairingRoute
import io.github.rashkash103.hermes.ui.signin.ReSignInRoute
import io.github.rashkash103.hermes.ui.thread.ThreadRoute

/** Top level: pairing until a bridge is known, then the thread. */
@Composable
fun HermesAppContent(viewModel: AppViewModel, pairingLink: String?) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  val motion = MaterialTheme.motionScheme
  Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
    AnimatedContent(
      targetState = state::class,
      transitionSpec = { fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec()) },
      label = "app",
    ) { kind ->
      when (kind) {
        AppState.Loading::class -> Box(Modifier.fillMaxSize())
        AppState.Unpaired::class -> PairingRoute(initialLink = pairingLink)
        AppState.SignInRequired::class -> ReSignInRoute(onUnpair = viewModel::unpair)
        else -> ThreadRoute(onUnpair = viewModel::unpair)
      }
    }
  }
}
