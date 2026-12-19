package io.github.rashkash103.hermes.ui.artifacts

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.ArtifactImages
import io.github.rashkash103.hermes.ui.artifacts.Dashboard.Tone
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.time.temporal.WeekFields
import java.util.Locale

/** The UI's locale, read so a language change recomposes. */
@Composable
private fun locale(): Locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]

/** Where dashboard pictures come from; null in previews, which draw the placeholder. */
val LocalArtifactImages = staticCompositionLocalOf<ArtifactImages?> { null }

/** How a date reads on a tile: a countdown while it's ahead, then "Out". */
internal fun countdown(date: LocalDate, today: LocalDate, locale: Locale = Locale.getDefault()): String {
  val days = ChronoUnit.DAYS.between(today, date)
  return when {
    days == 0L -> "Today"
    days == 1L -> "Tomorrow"
    days in 2..59 -> "In $days days"
    days >= 60 -> date.format(DateTimeFormatter.ofPattern(if (date.year == today.year) "MMM d" else "MMM d, yyyy", locale))
    days >= -14 -> "Just out"
    else -> "Out"
  }
}

/** Covers in a row, each with its title, and a countdown or badge on the picture. */
@Composable
internal fun GalleryView(g: Dashboard.Gallery, today: LocalDate = LocalDate.now()) {
  val ratio = when (g.shape) {
    "square" -> 1f
    "wide" -> 16f / 9f
    else -> 2f / 3f
  }
  val width = when (g.shape) {
    "wide" -> 248.dp
    "square" -> 144.dp
    else -> 132.dp
  }
  LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(end = 4.dp), modifier = Modifier.testTag("dashboard-gallery")) {
    items(g.items) { t ->
      Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Cover(t, ratio, today)
        Spacer(Modifier.height(6.dp))
        Text(t.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        t.subtitle?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
      }
    }
  }
}

@Composable
private fun Cover(t: Dashboard.Tile, ratio: Float, today: LocalDate) {
  val colors = MaterialTheme.colorScheme
  val images = LocalArtifactImages.current
  var bitmap by remember(t.image) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
  if (images != null && t.image != null) {
    LaunchedEffect(t.image) { bitmap = images.load(t.image)?.asImageBitmap() }
  }
  Box(
    Modifier.fillMaxWidth().aspectRatio(ratio).clip(RoundedCornerShape(20.dp))
      .background(Brush.verticalGradient(listOf(colors.secondaryContainer, colors.tertiaryContainer))),
  ) {
    // The title's first letter until the picture comes (or when there is none).
    if (bitmap == null) Text(
      t.title.take(1).uppercase(),
      style = MaterialTheme.typography.displayMedium,
      color = colors.onSecondaryContainer.copy(alpha = 0.6f),
      modifier = Modifier.align(Alignment.Center),
    )
    androidx.compose.animation.AnimatedVisibility(bitmap != null, enter = fadeIn(tween(400)), modifier = Modifier.fillMaxSize()) {
      bitmap?.let { Image(it, contentDescription = t.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
    val label = t.badge ?: t.date?.let { countdown(it, today, locale()) }
    label?.let { text ->
      val toneOf = t.tone ?: if (t.date != null && !t.date.isAfter(today)) Tone.Good else Tone.Neutral
      val tone = toneColors(toneOf)
      // A neutral badge sits on a surface pill, which reads on any picture.
      val (bg, fg) = if (toneOf == Tone.Neutral) colors.surfaceContainerLowest.copy(alpha = 0.92f) to colors.onSurface else tone.container to tone.onContainer
      Surface(color = bg, contentColor = fg, shape = CircleShape, modifier = Modifier.padding(8.dp).align(Alignment.TopStart)) {
        Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
      }
    }
  }
}

/**
 * A month grid: days with something on them carry dots in its tones, today is ringed, and the day
 * picked lists what's on. With no day picked, it lists what's left of the month.
 */
@Composable
internal fun CalendarView(c: Dashboard.Calendar, today: LocalDate = LocalDate.now()) {
  val colors = MaterialTheme.colorScheme
  val byDay = remember(c) { c.events.groupBy { it.date } }
  val first = remember(c) {
    c.month ?: (c.events.firstOrNull { !it.date.isBefore(today) } ?: c.events.last()).date.let(YearMonth::from)
  }
  var shown by rememberSaveable(c) { mutableStateOf(first.toString()) }
  var picked by rememberSaveable(c) { mutableStateOf<String?>(null) }
  val month = YearMonth.parse(shown)
  val week = WeekFields.of(locale())
  Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("dashboard-calendar")) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(
        month.atDay(1).format(DateTimeFormatter.ofPattern("MMMM yyyy", locale())),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.weight(1f).padding(start = 4.dp),
      )
      IconButton(onClick = { shown = month.minusMonths(1).toString(); picked = null }) { Icon(painterResource(R.drawable.ic_chevron_left), "Previous month") }
      IconButton(onClick = { shown = month.plusMonths(1).toString(); picked = null }) { Icon(painterResource(R.drawable.ic_chevron_right), "Next month") }
    }
    Row {
      (0 until 7).forEach { i ->
        Text(
          week.firstDayOfWeek.plus(i.toLong()).getDisplayName(TextStyle.NARROW, locale()),
          style = MaterialTheme.typography.labelMedium,
          color = colors.onSurfaceVariant,
          textAlign = TextAlign.Center,
          modifier = Modifier.weight(1f),
        )
      }
    }
    AnimatedContent(
      targetState = month,
      transitionSpec = {
        val forward = targetState > initialState
        (slideInHorizontally { if (forward) it / 3 else -it / 3 } + fadeIn()) togetherWith (slideOutHorizontally { if (forward) -it / 3 else it / 3 } + fadeOut())
      },
      label = "month",
    ) { m ->
      val lead = (m.atDay(1).dayOfWeek.value - week.firstDayOfWeek.value + 7) % 7
      val cells = List(lead) { null } + (1..m.lengthOfMonth()).map { m.atDay(it) }
      Column {
        cells.chunked(7).forEach { row ->
          Row {
            row.forEach { day -> DayCell(day, today, day?.toString() == picked, byDay[day].orEmpty(), Modifier.weight(1f)) { picked = if (picked == it) null else it } }
            repeat(7 - row.size) { Spacer(Modifier.weight(1f)) }
          }
        }
      }
    }
    val pickedDay = picked?.let(LocalDate::parse)
    val agenda = if (pickedDay != null) byDay[pickedDay].orEmpty()
    else c.events.filter { YearMonth.from(it.date) == month && (month != YearMonth.from(today) || !it.date.isBefore(today)) }
    if (agenda.isEmpty()) {
      Text(
        if (pickedDay != null) "Nothing on this day." else "Nothing else this month.",
        style = MaterialTheme.typography.bodyMedium,
        color = colors.onSurfaceVariant,
        modifier = Modifier.padding(4.dp),
      )
    }
    agenda.forEach { e -> AgendaRow(e) }
  }
}

@Composable
private fun DayCell(day: LocalDate?, today: LocalDate, picked: Boolean, events: List<Dashboard.Happening>, modifier: Modifier, onPick: (String) -> Unit) {
  val colors = MaterialTheme.colorScheme
  Column(modifier.height(48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    if (day == null) return@Column
    val isToday = day == today
    val dayLocale = locale()
    Box(
      Modifier.size(34.dp).clip(CircleShape)
        .background(if (picked) colors.primary else Color.Transparent)
        .then(if (isToday && !picked) Modifier.border(BorderStroke(1.5.dp, colors.primary), CircleShape) else Modifier)
        .clickable { onPick(day.toString()) }
        .semantics {
          selected = picked
          contentDescription = day.format(DateTimeFormatter.ofPattern("EEEE d MMMM", dayLocale)) +
            if (events.isEmpty()) "" else ", ${events.size} on"
        },
      contentAlignment = Alignment.Center,
    ) {
      Text(
        day.dayOfMonth.toString(),
        style = MaterialTheme.typography.bodyMedium,
        color = when {
          picked -> colors.onPrimary
          isToday -> colors.primary
          else -> colors.onSurface
        },
      )
    }
    Row(Modifier.padding(top = 3.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
      events.take(3).forEach { e ->
        Box(Modifier.size(5.dp).clip(CircleShape).background(e.tone?.let { toneColors(it).strong } ?: colors.primary))
      }
    }
  }
}

@Composable
private fun AgendaRow(e: Dashboard.Happening) {
  val colors = MaterialTheme.colorScheme
  Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Surface(color = colors.surfaceContainerHigh, shape = RoundedCornerShape(14.dp), modifier = Modifier.size(48.dp)) {
      Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(e.date.dayOfMonth.toString(), style = MaterialTheme.typography.titleMedium)
        Text(e.date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale()), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
      }
    }
    Column(Modifier.weight(1f)) {
      Text(e.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
      e.time?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant) }
    }
    e.tone?.let { Box(Modifier.size(10.dp).clip(CircleShape).background(toneColors(it).strong)) }
  }
}
