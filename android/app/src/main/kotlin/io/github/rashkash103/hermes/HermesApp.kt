package io.github.rashkash103.hermes

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import io.github.rashkash103.hermes.data.SettingsStore
import io.github.rashkash103.hermes.update.UpdateNotices
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@HiltAndroidApp
class HermesApp : Application() {
  @Inject lateinit var settings: SettingsStore

  override fun onCreate() {
    super.onCreate()
    UpdateNotices.channels(this)
    // The daily look for a newer release, while it's wanted.
    CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
      settings.checkUpdates.collect { on ->
        // Where WorkManager isn't set up (unit tests' Robolectric app), there's nothing to schedule.
        runCatching { UpdateNotices.scheduleCheck(this@HermesApp, on && BuildConfig.UPDATES) }
      }
    }
  }
}
