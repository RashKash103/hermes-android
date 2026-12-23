package io.github.rashkash103.hermes.capture

import android.app.PendingIntent
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.rashkash103.hermes.MainActivity

/** A Quick Settings tile that opens a new thread, ready to type. */
class NewThreadTile : TileService() {
  override fun onStartListening() {
    qsTile?.apply {
      state = Tile.STATE_INACTIVE
      updateTile()
    }
  }

  override fun onClick() {
    val open = PendingIntent.getActivity(
      this,
      0,
      newThreadIntent(this),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    // Unlocks first on a locked phone, then opens the app over the shade.
    unlockAndRun { startActivityAndCollapse(open) }
  }

  companion object {
    /** Opens MainActivity on a new, empty thread. */
    const val ACTION_NEW_THREAD = "io.github.rashkash103.hermes.action.NEW_THREAD"

    /** Opens MainActivity on a new thread with dictation already listening. */
    const val ACTION_NEW_VOICE_THREAD = "io.github.rashkash103.hermes.action.NEW_VOICE_THREAD"

    /** Opens MainActivity on a new thread made temporary (docs/temporary.md). */
    const val ACTION_NEW_TEMPORARY_THREAD = "io.github.rashkash103.hermes.action.NEW_TEMPORARY_THREAD"

    fun temporaryThreadIntent(context: android.content.Context) = Intent(context, MainActivity::class.java)
      .setAction(ACTION_NEW_TEMPORARY_THREAD)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun newThreadIntent(context: android.content.Context) = Intent(context, MainActivity::class.java)
      .setAction(ACTION_NEW_THREAD)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun voiceThreadIntent(context: android.content.Context) = Intent(context, MainActivity::class.java)
      .setAction(ACTION_NEW_VOICE_THREAD)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  }
}
