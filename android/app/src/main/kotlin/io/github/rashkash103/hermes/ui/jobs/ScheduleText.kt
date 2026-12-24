package io.github.rashkash103.hermes.ui.jobs

import android.text.format.DateFormat
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import io.github.rashkash103.hermes.data.CronText

/**
 * A routine's schedule in words ("At 07:00 AM, every day, Monday through Friday"). A cron schedule
 * shows its expression ("0 7 * * 1-5") on a tap, and its words again on the next.
 */
@Composable
fun ScheduleText(schedule: String, style: TextStyle, color: Color, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) {
  val context = LocalContext.current
  val words = remember(schedule) { CronText.describe(schedule, use24Hour = DateFormat.is24HourFormat(context)) }
  if (words == null) {
    val said = remember(schedule) { CronText.localTimes(schedule, DateFormat.is24HourFormat(context)) }
    Text(said, style = style, color = color, maxLines = maxLines, modifier = modifier.testTag("schedule"))
    return
  }
  var raw by rememberSaveable(schedule) { mutableStateOf(false) }
  AnimatedContent(
    raw,
    transitionSpec = { fadeIn() togetherWith fadeOut() },
    modifier = modifier
      .clickable(onClickLabel = if (raw) "Show in words" else "Show the cron expression") { raw = !raw }
      .semantics { onClick(if (raw) "Show in words" else "Show the cron expression") { raw = !raw; true } }
      .testTag("schedule"),
    label = "schedule",
  ) { showRaw ->
    if (showRaw) {
      Text(schedule, style = style.copy(fontFamily = FontFamily.Monospace), color = color, maxLines = maxLines)
    } else {
      Text(words, style = style, color = color, maxLines = maxLines)
    }
  }
}
