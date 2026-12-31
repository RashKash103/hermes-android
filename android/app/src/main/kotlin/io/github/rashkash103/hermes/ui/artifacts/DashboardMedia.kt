package io.github.rashkash103.hermes.ui.artifacts

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.verticalScroll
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

/** The dashboard's tiles, so a calendar day can say what its gallery knows of the same thing. */
val LocalDashboardTiles = staticCompositionLocalOf<List<Dashboard.Tile>> { emptyList() }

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
  var open by remember(g) { mutableStateOf<Dashboard.Tile?>(null) }
  val uri = androidx.compose.ui.platform.LocalUriHandler.current
  LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(end = 4.dp), modifier = Modifier.testTag("dashboard-gallery")) {
    items(g.items) { t ->
      // With more to say it opens a sheet; with only a link, the link.
      val onTap: (() -> Unit)? = when {
        t.more.details != null || t.more.links.isNotEmpty() -> { { open = t } }
        t.more.url != null -> { { runCatching { uri.openUri(t.more.url) } } }
        else -> null
      }
      Column(
        Modifier.width(width)
          .then(if (onTap != null) Modifier.clickable(onClickLabel = "Open ${t.title}") { onTap() } else Modifier),
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        Cover(t, ratio, today)
        Spacer(Modifier.height(6.dp))
        // Always two lines' room, so the row keeps its height as tiles scroll by.
        Text(t.title, style = MaterialTheme.typography.titleSmall, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        t.subtitle?.let { DriftingLine(it) }
      }
    }
  }
  open?.let { t -> ReleaseSheet(t.title, t.subtitle, t.image, t.badge ?: t.date?.let { longDate(it) }, t.more) { open = null } }
}

/**
 * One line that, when it doesn't fit, now and then drifts slowly across to show the rest and comes
 * back: not a ticker, just a look every few seconds.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun DriftingLine(text: String, modifier: Modifier = Modifier) {
  // Only a line that overflows drifts; once it does it keeps to that (its layout is then unbounded).
  var overflows by remember(text) { mutableStateOf(false) }
  Text(
    text,
    style = MaterialTheme.typography.labelMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    maxLines = 1,
    softWrap = false,
    overflow = if (overflows) TextOverflow.Clip else TextOverflow.Ellipsis,
    onTextLayout = { if (it.hasVisualOverflow) overflows = true },
    modifier = modifier.then(
      if (!overflows) Modifier
      else Modifier.basicMarquee(
        iterations = Int.MAX_VALUE,
        initialDelayMillis = 2_500,
        repeatDelayMillis = 6_000,
        spacing = androidx.compose.foundation.MarqueeSpacing.fractionOfContainer(1f / 4f),
        velocity = 24.dp,
      ),
    ),
  )
}

@Composable
private fun longDate(d: LocalDate): String = d.format(DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", locale()))

/** What a dashboard knows of one thing: its picture, when, the details Hermes wrote, and its links. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun ReleaseSheet(title: String, subtitle: String?, image: String?, whenText: String?, more: Dashboard.More, onDismiss: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  val uri = androidx.compose.ui.platform.LocalUriHandler.current
  androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.testTag("dashboard-detail")) {
    Column(
      Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
        if (image != null) {
          Box(Modifier.width(96.dp)) { Cover(Dashboard.Tile(title, null, image, null, null, null), 2f / 3f, LocalDate.now()) }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(title, style = MaterialTheme.typography.headlineSmall)
          subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant) }
          whenText?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = colors.primary) }
        }
      }
      more.details?.let {
        com.mikepenz.markdown.m3.Markdown(com.mikepenz.markdown.model.rememberMarkdownState(it, immediate = true), modifier = Modifier.fillMaxWidth())
      }
      val links = (listOfNotNull(more.url?.let { Dashboard.Link("Open", it) }) + more.links).distinctBy { it.url }
      links.forEach { l ->
        // The host shows under each label: the label is the model's, where it goes is the URL's.
        Surface(
          onClick = { runCatching { uri.openUri(l.url) } },
          color = colors.surfaceContainerHigh,
          shape = RoundedCornerShape(16.dp),
          modifier = Modifier.fillMaxWidth().testTag("dashboard-link"),
        ) {
          Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(painterResource(R.drawable.ic_open_in_new), null, Modifier.size(20.dp), tint = colors.primary)
            Column(Modifier.weight(1f)) {
              Text(l.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
              Text(Dashboard.hostOf(l.url), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
          }
        }
      }
    }
  }
}

@Composable
private fun Cover(t: Dashboard.Tile, ratio: Float, today: LocalDate) {
  val colors = MaterialTheme.colorScheme
  val images = LocalArtifactImages.current
  val kept = remember(t.image) { t.image?.let { images?.peek(it) }?.asImageBitmap() }
  var bitmap by remember(t.image) { mutableStateOf(kept) }
  if (images != null && t.image != null && kept == null) {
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
    // A picture already in memory is just there; only one arriving now fades in.
    androidx.compose.animation.AnimatedVisibility(bitmap != null, enter = if (kept != null) EnterTransition.None else fadeIn(tween(400)), modifier = Modifier.fillMaxSize()) {
      bitmap?.let { Image(it, contentDescription = t.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
    val label = t.badge ?: t.date?.let { countdown(it, today, locale()) }
    label?.let { text ->
      val toneOf = t.tone ?: if (t.date != null && !t.date.isAfter(today)) Tone.Good else Tone.Neutral
      val tone = toneColors(toneOf)
      // A neutral badge sits on a surface pill, which reads on any picture.
      val (bg, fg) = if (toneOf == Tone.Neutral) colors.surfaceContainerLowest.copy(alpha = 0.92f) to colors.onSurface else tone.container to tone.onContainer
      Surface(color = bg, contentColor = fg, shape = CircleShape, modifier = Modifier.padding(8.dp).align(Alignment.TopStart)) {
        Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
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
    val tiles = LocalDashboardTiles.current
    var open by remember(c) { mutableStateOf<Dashboard.Happening?>(null) }
    agenda.forEach { e -> AgendaRow(e) { open = e } }
    open?.let { e ->
      // A day says what it knows; what it doesn't, the gallery's tile of the same name may.
      val tile = tiles.firstOrNull { it.title.equals(e.title, ignoreCase = true) }
      val more = if (e.more.isEmpty) tile?.more ?: e.more else e.more
      ReleaseSheet(e.title, e.subtitle ?: tile?.subtitle, e.image ?: tile?.image, listOfNotNull(longDate(e.date), e.time).joinToString(" · "), more) { open = null }
    }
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
private fun AgendaRow(e: Dashboard.Happening, onOpen: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClickLabel = "Details", onClick = onOpen)
      .padding(vertical = 4.dp).testTag("agenda-row"),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Surface(color = colors.surfaceContainerHigh, shape = RoundedCornerShape(14.dp), modifier = Modifier.size(48.dp)) {
      Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(e.date.dayOfMonth.toString(), style = MaterialTheme.typography.titleMedium)
        Text(e.date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale()), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
      }
    }
    Column(Modifier.weight(1f)) {
      Text(e.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
      listOfNotNull(e.time, e.subtitle).joinToString(" · ").ifEmpty { null }?.let { DriftingLine(it) }
    }
    e.tone?.let { Box(Modifier.size(10.dp).clip(CircleShape).background(toneColors(it).strong)) }
  }
}
