package io.github.rashkash103.hermes.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import androidx.core.net.toUri
import android.content.Intent
import android.content.pm.PackageInstaller
import io.github.rashkash103.hermes.data.AppRelease
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * The app's releases on GitHub: whether a newer one is out, and installing it. The APK must match
 * the release's SHA256SUMS, and Android itself only installs it over this app if the same key
 * signed both.
 */
class AppUpdater(
  private val context: Context,
  private val client: OkHttpClient,
  /** This app's versionName and flavor (BuildConfig). */
  private val current: String,
  private val flavor: String,
) {
  /** The newest release, if it's newer than this app; null when there's none or GitHub can't say. */
  suspend fun latest(): AppRelease? = withContext(Dispatchers.IO) {
    val request = Request.Builder().url(AppRelease.LATEST)
      .header("Accept", "application/vnd.github+json")
      .header("User-Agent", "hermes-android")
      .build()
    client.newCall(request).execute().use { r ->
      if (!r.isSuccessful) throw IOException("GitHub answered ${r.code}")
      AppRelease.parse(r.body.string(), current, flavor)
    }
  }

  /** Downloads [release]'s APK, reporting how far as 0..1, and checks it; the file, or an error. */
  suspend fun download(release: AppRelease, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
    val sums = get(release.sums.url).use { it.body.string() }
    val want = AppRelease.checksum(sums, release.apk.name) ?: throw IOException("The release doesn't list a checksum for ${release.apk.name}.")
    val dir = File(context.cacheDir, "updates").apply { mkdirs() }
    dir.listFiles()?.forEach { it.delete() }
    val file = File(dir, release.apk.name)
    val digest = MessageDigest.getInstance("SHA-256")
    get(release.apk.url).use { r ->
      val total = r.body.contentLength().takeIf { it > 0 } ?: release.apk.size
      var read = 0L
      r.body.byteStream().use { input ->
        file.outputStream().use { out ->
          val buf = ByteArray(64 * 1024)
          while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            digest.update(buf, 0, n)
            read += n
            if (total > 0) progress((read.toFloat() / total).coerceAtMost(1f))
          }
        }
      }
    }
    val got = digest.digest().joinToString("") { "%02x".format(it) }
    if (got != want) {
      file.delete()
      throw IOException("The download doesn't match the release's checksum, so it wasn't installed.")
    }
    file
  }

  /** Whether Android lets this app install updates; if not, [allowIntent] opens where it's allowed. */
  fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

  fun allowIntent(): Intent =
    Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

  /** Hands [apk] to Android's installer, which asks the user; [InstallResult] hears how it went. */
  fun install(apk: File) {
    val installer = context.packageManager.packageInstaller
    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
      setAppPackageName(context.packageName)
      setSize(apk.length())
    }
    val id = installer.createSession(params)
    installer.openSession(id).use { session ->
      session.openWrite("update.apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; session.fsync(out) }
      val intent = Intent(context, InstallResult::class.java).setPackage(context.packageName)
      val pending = PendingIntent.getBroadcast(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
      session.commit(pending.intentSender)
    }
  }

  private fun get(url: String) = client.newCall(Request.Builder().url(url).header("User-Agent", "hermes-android").build()).execute().also {
    if (!it.isSuccessful) {
      it.close()
      throw IOException("GitHub answered ${it.code}")
    }
  }
}

/** The installer's answer: it needs the user's OK (shown at once), or it failed. */
class InstallResult : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
      PackageInstaller.STATUS_PENDING_USER_ACTION -> {
        val confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) ?: return
        context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      }
      // Installing over this app ends it, so success is never heard here.
      PackageInstaller.STATUS_SUCCESS -> Unit
      PackageInstaller.STATUS_FAILURE_ABORTED -> failure.value = null
      else -> failure.value = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Android didn't install the update."
    }
  }

  companion object {
    private val failure = MutableStateFlow<String?>(null)

    /** Why the last install failed, until it's read. */
    val failed: StateFlow<String?> = failure.asStateFlow()

    fun clear() {
      failure.value = null
    }
  }
}
