package io.github.rashkash103.hermes.data

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import android.util.Base64
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import io.github.rashkash103.hermes.R
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** One of the phone's abilities Hermes can call as a tool (docs/device.md, "Phone tools"). */
enum class Ability(val wire: String, val background: Boolean) {
  Location("location", true),
  Alarm("alarm", true),
  CalendarEvents("calendar_events", true),
  AddCalendarEvent("add_calendar_event", true),
  Photo("photo", false),
  TaskerTasks("tasker_tasks", true),
  TaskerRun("tasker_run", true),
  ;

  /** Whether "Ask each time" asks: listing the tasks the user allowed doesn't need to. */
  val asks: Boolean get() = this != TaskerTasks

  /** The setting that governs it: both calendar abilities share one. */
  val setting: Setting get() = when (this) {
    Location -> Setting.Location
    Alarm -> Setting.Alarm
    CalendarEvents, AddCalendarEvent -> Setting.Calendar
    Photo -> Setting.Photo
    TaskerTasks, TaskerRun -> Setting.Tasker
  }

  /** Android permissions it needs at run time. */
  val permissions: List<String> get() = when (this) {
    Location -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    CalendarEvents -> listOf(Manifest.permission.READ_CALENDAR)
    AddCalendarEvent -> listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
    TaskerRun -> listOf(TaskerProtocol.RUN_PERMISSION)
    Alarm, Photo, TaskerTasks -> emptyList()
  }

  enum class Setting(val key: String) { Location("phone_location_mode"), Alarm("phone_alarm_mode"), Calendar("phone_calendar_mode"), Photo("phone_photo_mode"), Tasker("phone_tasker_mode") }

  companion object {
    fun of(wire: String?) = entries.firstOrNull { it.wire == wire }
  }
}

/** A tool's answer: {ok: true, value} or {ok: false, error}, as Hermes' PluginRequestResult. */
object ToolAnswer {
  fun ok(value: JsonObject) = buildJsonObject {
    put("ok", true)
    put("value", value)
  }

  fun failed(why: String) = buildJsonObject {
    put("ok", false)
    put("error", why.take(500))
  }
}

/**
 * Does what Hermes asked of the phone, once the user (or their setting) allowed it. [background]
 * is a routine's ask with nobody looking: an alarm then needs Android's "Display over other apps"
 * (as Tasker does), or becomes a notification to tap.
 */
class PhoneAbilities(
  private val context: Context,
  private val location: PhoneLocation,
  private val places: suspend () -> List<Arrival>,
  private val appVisible: () -> Boolean,
  private val tasker: TaskerRunner,
) {
  fun granted(a: Ability): Boolean = when (a) {
    Ability.Location -> location.allowed()
    else -> a.permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
  }

  /** Whether a routine can read the location with the app closed: Android's "Allow all the time". */
  fun locationAlways(): Boolean = context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

  fun canOverlay(): Boolean = Settings.canDrawOverlays(context)

  suspend fun run(a: Ability, payload: JsonObject, background: Boolean): JsonObject = try {
    if (!granted(a)) {
      ToolAnswer.failed("The Hermes app doesn't have Android's ${permissionName(a)} permission. The user can allow it in Hermes on this phone, in the app's settings.")
    } else {
      when (a) {
        Ability.Location -> located(background)
        Ability.Alarm -> alarm(payload, background)
        Ability.CalendarEvents -> events(payload)
        Ability.AddCalendarEvent -> addEvent(payload)
        Ability.Photo -> ToolAnswer.failed("A photo needs the user to pick it in the app.")
        Ability.TaskerTasks -> tasker.tasks()
        Ability.TaskerRun -> tasker.run(payload)
      }
    }
  } catch (e: SecurityException) {
    ToolAnswer.failed("Android refused it: ${e.message ?: "a permission is missing"}.")
  }

  private fun permissionName(a: Ability) = when (a) {
    Ability.Location -> "location"
    Ability.CalendarEvents, Ability.AddCalendarEvent -> "calendar"
    Ability.TaskerRun -> "Tasker \"run tasks\""
    else -> "needed"
  }

  private suspend fun located(background: Boolean): JsonObject {
    if (background && !locationAlways()) {
      return ToolAnswer.failed("The phone can't read its location for routines: Android's location permission for Hermes isn't \"Allow all the time\".")
    }
    return when (val l = location.here(address = true)) {
      is Located.Failed -> ToolAnswer.failed(l.why)
      is Located.Found -> ToolAnswer.ok(
        buildJsonObject {
          put("latitude", l.fix.latitude)
          put("longitude", l.fix.longitude)
          l.fix.accuracyM?.let { put("accuracy_m", it) }
          put("age_s", l.fix.ageS)
          l.fix.address?.takeIf { it.isNotBlank() }?.let { put("address", it.take(300)) }
          placeAt(l.fix)?.let { put("place", it.take(80)) }
        },
      )
    }
  }

  /** The user's own saved place (an arrival routine's) the phone is in, if any. */
  private suspend fun placeAt(f: Fix): String? = runCatching { places() }.getOrDefault(emptyList())
    .map { it to distanceM(f.latitude, f.longitude, it.lat, it.lon) }
    .filter { (p, d) -> d <= p.radiusM + (f.accuracyM ?: 0) / 2 }
    .minByOrNull { it.second }?.first?.name

  private fun alarm(p: JsonObject, background: Boolean): JsonObject {
    val hour = p.int("hour")?.takeIf { it in 0..23 } ?: return ToolAnswer.failed("An alarm needs an hour from 0 to 23.")
    val minute = p.int("minute")?.takeIf { it in 0..59 } ?: return ToolAnswer.failed("An alarm needs a minute from 0 to 59.")
    val label = p.str("label").orEmpty().take(80).ifBlank { "Hermes" }
    val intent = Intent(AlarmClock.ACTION_SET_ALARM)
      .putExtra(AlarmClock.EXTRA_HOUR, hour)
      .putExtra(AlarmClock.EXTRA_MINUTES, minute)
      .putExtra(AlarmClock.EXTRA_MESSAGE, label)
      .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (intent.resolveActivity(context.packageManager) == null) return ToolAnswer.failed("No Clock app on the phone takes alarms from other apps.")
    val time = "%02d:%02d".format(hour, minute)
    val setIn = when {
      !background || appVisible() -> {
        context.startActivity(intent)
        "clock"
      }
      canOverlay() -> {
        OverlayLauncher.start(context, intent)
        "clock"
      }
      else -> {
        tapToSet(intent, time, label)
        "notification"
      }
    }
    return ToolAnswer.ok(
      buildJsonObject {
        put("time", time)
        put("label", label)
        put("set_in", setIn)
      },
    )
  }

  /** Without "Display over other apps", Android lets the user's tap open the Clock app, not a routine. */
  private fun tapToSet(intent: Intent, time: String, label: String) {
    val nm = context.getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel(CHANNEL_ASKS, "Hermes asking this phone", NotificationManager.IMPORTANCE_HIGH))
    val tap = PendingIntent.getActivity(context, time.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    nm.notify(
      "alarm:$time:$label", 0,
      NotificationCompat.Builder(context, CHANNEL_ASKS)
        .setSmallIcon(R.drawable.ic_turtle)
        .setContentTitle("Tap to set an alarm for $time")
        .setContentText(label)
        .setContentIntent(tap)
        .setAutoCancel(true)
        .build(),
    )
  }

  @SuppressLint("MissingPermission") // granted() first
  private suspend fun events(p: JsonObject): JsonObject = withContext(Dispatchers.IO) {
    val start = instant(p.str("start")) ?: return@withContext ToolAnswer.failed("start must be an ISO 8601 time.")
    val end = instant(p.str("end")) ?: return@withContext ToolAnswer.failed("end must be an ISO 8601 time.")
    if (end <= start || end - start > 62L * 86_400_000) return@withContext ToolAnswer.failed("end must come after start, by at most 62 days.")
    val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
      android.content.ContentUris.appendId(it, start)
      android.content.ContentUris.appendId(it, end)
    }.build()
    val cols = arrayOf(
      CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
      CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
    )
    val zone = ZoneId.systemDefault()
    val value = buildJsonObject {
      putJsonArray("events") {
        context.contentResolver.query(uri, cols, null, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
          var n = 0
          while (c.moveToNext() && n++ < 200) {
            val allDay = c.getInt(3) == 1
            // All-day events are stored at UTC midnight.
            val z = if (allDay) ZoneOffset.UTC else zone
            fun at(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(z).let { if (allDay) it.toLocalDate().toString() else it.toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME) }
            add(
              buildJsonObject {
                put("title", c.getString(0).orEmpty().take(200))
                put("start", at(c.getLong(1)))
                put("end", at(c.getLong(2)))
                put("all_day", allDay)
                c.getString(4)?.takeIf { it.isNotBlank() }?.let { put("location", it.take(200)) }
                c.getString(5)?.takeIf { it.isNotBlank() }?.let { put("calendar", it.take(200)) }
              },
            )
          }
        }
      }
    }
    ToolAnswer.ok(value)
  }

  @SuppressLint("MissingPermission") // granted() first
  private suspend fun addEvent(p: JsonObject): JsonObject = withContext(Dispatchers.IO) {
    val title = p.str("title")?.take(200)?.takeIf { it.isNotBlank() } ?: return@withContext ToolAnswer.failed("An event needs a title.")
    val allDay = (p["all_day"] as? JsonPrimitive)?.booleanOrNull == true
    val (start, end) = if (allDay) {
      val s = date(p.str("start")) ?: return@withContext ToolAnswer.failed("start must be a date.")
      val e = date(p.str("end"))?.let { if (it <= s) s.plusDays(1) else it } ?: s.plusDays(1)
      s.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() to e.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    } else {
      val s = instant(p.str("start")) ?: return@withContext ToolAnswer.failed("start must be an ISO 8601 time.")
      val e = instant(p.str("end"))?.takeIf { it > s } ?: (s + 3_600_000)
      s to e
    }
    val calendar = writableCalendar() ?: return@withContext ToolAnswer.failed("The phone has no calendar it can add events to.")
    val values = ContentValues().apply {
      put(CalendarContract.Events.CALENDAR_ID, calendar.first)
      put(CalendarContract.Events.TITLE, title)
      put(CalendarContract.Events.DTSTART, start)
      put(CalendarContract.Events.DTEND, end)
      put(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
      put(CalendarContract.Events.EVENT_TIMEZONE, if (allDay) "UTC" else ZoneId.systemDefault().id)
      p.str("location")?.let { put(CalendarContract.Events.EVENT_LOCATION, it.take(200)) }
      p.str("notes")?.let { put(CalendarContract.Events.DESCRIPTION, it.take(2000)) }
    }
    context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values) ?: return@withContext ToolAnswer.failed("The calendar didn't take the event.")
    ToolAnswer.ok(
      buildJsonObject {
        put("title", title)
        put("start", p.str("start").orEmpty())
        put("end", p.str("end").orEmpty())
        put("calendar", calendar.second)
      },
    )
  }

  /** The primary calendar the user can write to, else the first one: (id, name). */
  @SuppressLint("MissingPermission")
  private fun writableCalendar(): Pair<Long, String>? {
    val cols = arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, CalendarContract.Calendars.IS_PRIMARY)
    val where = "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ${CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR} AND ${CalendarContract.Calendars.VISIBLE} = 1"
    return context.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, cols, where, null, null)?.use { c ->
      var first: Pair<Long, String>? = null
      while (c.moveToNext()) {
        val row = c.getLong(0) to c.getString(1).orEmpty()
        if (c.getInt(2) == 1) return@use row
        if (first == null) first = row
      }
      first
    }
  }

  companion object {
    /** A Tasker run's inputs as a person reads them: "unit: percent, room: kitchen". */
    fun inputsText(p: JsonObject): String = (p["inputs"] as? JsonObject).orEmpty().entries
      .joinToString(", ") { (k, v) -> "$k: ${(v as? JsonPrimitive)?.contentOrNull.orEmpty().take(60)}" }

    const val CHANNEL_ASKS = "phone_asks"

    /** A time as the tool gives it (ISO 8601, local without an offset; a date is its midnight). */
    fun instant(s: String?, zone: ZoneId = ZoneId.systemDefault()): Long? {
      if (s.isNullOrBlank()) return null
      return runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { LocalDate.parse(s).atStartOfDay(zone).toInstant().toEpochMilli() }.getOrNull()
    }

    fun date(s: String?): LocalDate? = s?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
      val r = 6_371_000.0
      val dLat = Math.toRadians(lat2 - lat1)
      val dLon = Math.toRadians(lon2 - lon1)
      val a = Math.sin(dLat / 2).let { it * it } + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.sin(dLon / 2).let { it * it }
      return 2 * r * Math.asin(Math.sqrt(a))
    }

    /** A picked photo as the tool's answer: at most 2048 px on its long side, as JPEG. */
    suspend fun photo(context: Context, uri: Uri): JsonObject = withContext(Dispatchers.IO) {
      try {
        val src = ImageDecoder.createSource(context.contentResolver, uri)
        val bmp = ImageDecoder.decodeBitmap(src) { d, info, _ ->
          val long = maxOf(info.size.width, info.size.height)
          if (long > 2048) d.setTargetSampleSize((long + 2047) / 2048)
          d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
        ToolAnswer.ok(
          buildJsonObject {
            put("mime", "image/jpeg")
            put("name", (uri.lastPathSegment ?: "photo").substringAfterLast('/').take(80) + ".jpg")
            put("data_base64", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
          },
        )
      } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        ToolAnswer.failed("The phone couldn't read that photo.")
      }
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
  }
}

/**
 * Opens an activity from the background the way Tasker does: Android lets an app with "Display
 * over other apps" do that while it shows an overlay window, so a 1-pixel one is up for a moment.
 */
object OverlayLauncher {
  fun start(context: Context, intent: Intent) {
    val main = Handler(Looper.getMainLooper())
    main.post {
      val wm = context.getSystemService(WindowManager::class.java)
      val view = View(context)
      val params = WindowManager.LayoutParams(
        1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
        PixelFormat.TRANSLUCENT,
      )
      val shown = runCatching { wm.addView(view, params) }.isSuccess
      main.postDelayed({
        runCatching { context.startActivity(intent) }
        main.postDelayed({ if (shown) runCatching { wm.removeView(view) } }, 1_500)
      }, 150)
    }
  }
}
