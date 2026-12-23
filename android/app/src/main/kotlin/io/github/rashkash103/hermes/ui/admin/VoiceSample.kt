package io.github.rashkash103.hermes.ui.admin

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.rashkash103.hermes.data.Gateway
import io.github.rashkash103.hermes.voice.VoiceApi
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A voice heard before it's saved: which one is loading or playing, or why the last one couldn't. */
data class SampleState(val loading: String? = null, val playing: String? = null, val error: Pair<String, String>? = null) {
  companion object {
    /** What tells samples apart: the provider and the voice. */
    fun key(provider: String, voice: String?) = "$provider:${voice.orEmpty().trim()}"
  }
}

/** What the voice setup needs to play samples. */
class VoiceSamples(
  val state: SampleState,
  val onPlay: (provider: String, voice: String?) -> Unit,
  val onStop: () -> Unit,
)

@HiltViewModel
class VoiceSampleViewModel @Inject constructor(gateway: Gateway, @ApplicationContext private val context: Context) : ViewModel() {
  private val api = VoiceApi(gateway)
  private val _state = MutableStateFlow(SampleState())
  val state: StateFlow<SampleState> = _state.asStateFlow()
  private var job: Job? = null
  private var player: MediaPlayer? = null
  private var file: File? = null

  /** Samples heard before, kept so playing one again costs nothing: a file per provider and voice. */
  private val kept = File(context.cacheDir, "voice-samples")

  private fun nameOf(key: String) =
    java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)

  private fun keptFile(key: String): File? {
    val name = nameOf(key)
    return kept.listFiles { f -> f.nameWithoutExtension == name }?.firstOrNull()
  }

  private fun keep(key: String, audio: ByteArray, ext: String) {
    val name = nameOf(key)
    kept.mkdirs()
    File(kept, "$name.$ext").writeBytes(audio)
    kept.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(MAX_KEPT).forEach { it.delete() }
  }

  fun play(provider: String, voice: String?) {
    stop()
    val key = SampleState.key(provider, voice)
    _state.value = SampleState(loading = key)
    job = viewModelScope.launch {
      val known = withContext(Dispatchers.IO) { keptFile(key)?.let { f -> f.setLastModified(System.currentTimeMillis()); f.readBytes() to f.extension } }
      if (known != null) return@launch start(key, known.first, known.second)
      api.sample(provider, voice).fold(
        onSuccess = { (audio, ext) ->
          withContext(Dispatchers.IO) { runCatching { keep(key, audio, ext) } }
          start(key, audio, ext)
        },
        onFailure = { _state.value = SampleState(error = key to (it.message ?: "Hermes couldn't play it.")) },
      )
    }
  }

  private suspend fun start(key: String, audio: ByteArray, ext: String) {
    val f = File(context.cacheDir, "voice-sample.$ext")
    withContext(Dispatchers.IO) { f.writeBytes(audio) }
    file = f
    val p = MediaPlayer()
    try {
      p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
      p.setDataSource(f.path)
      p.setOnCompletionListener { stop() }
      p.setOnErrorListener { _, _, _ -> stop(); true }
      p.prepare()
      player = p
      _state.value = SampleState(playing = key)
      p.start()
    } catch (_: Exception) {
      p.release()
      _state.value = SampleState(error = key to "This phone couldn't play it.")
    }
  }

  fun stop() {
    job?.cancel()
    job = null
    player?.let { runCatching { it.stop() }; it.release() }
    player = null
    file?.delete()
    file = null
    if (_state.value.error == null) _state.value = SampleState()
  }

  override fun onCleared() = stop()

  private companion object {
    const val MAX_KEPT = 60
  }
}
