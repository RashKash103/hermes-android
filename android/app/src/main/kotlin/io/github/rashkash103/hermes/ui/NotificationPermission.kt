package io.github.rashkash103.hermes.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/**
 * Asks once per launch for permission to post notifications, which approvals and questions need
 * while the app is closed. Android stops showing the prompt after the user declines twice.
 */
@Composable
fun NotificationPermission() {
  val context = LocalContext.current
  var asked by rememberSaveable { mutableStateOf(false) }
  val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { asked = true }
  LaunchedEffect(Unit) {
    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    if (!granted && !asked) {
      asked = true
      launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
  }
}
