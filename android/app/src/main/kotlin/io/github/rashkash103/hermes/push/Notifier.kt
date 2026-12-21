package io.github.rashkash103.hermes.push

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.TypefaceSpan
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import io.github.rashkash103.hermes.MainActivity
import io.github.rashkash103.hermes.R
import java.util.concurrent.ConcurrentHashMap

/**
 * Android notifications for pushes: one per prompt or finished run, tagged so a later push
 * replaces or clears it. Approvals can be answered from the shade, through biometrics; questions
 * by reply or by one of their choices. The lock screen shows only that Hermes is waiting.
 */
class Notifier(private val context: Context, private val push: PushState? = null) : NoticeBoard, RunBoard {
  private val manager = NotificationManagerCompat.from(context)

  /** What each prompt notification showed, to restore it when an answer from it fails. */
  private val shown = ConcurrentHashMap<String, PromptNotice>()
  private val replied: MutableSet<String> = ConcurrentHashMap.newKeySet()

  private data class Working(val title: String?, val since: Long)
  private val working = ConcurrentHashMap<String, Working>()
  private val hermes = Person.Builder().setName("Hermes").setBot(true).setKey("hermes").build()
  private val you = Person.Builder().setName("You").setKey("you").build()

  init {
    manager.createNotificationChannelsCompat(
      listOf(
        NotificationChannelCompat.Builder(CHANNEL_PROMPTS, NotificationManager.IMPORTANCE_HIGH)
          .setName("Needs you")
          .setDescription("Approvals and questions from Hermes")
          .build(),
        NotificationChannelCompat.Builder(CHANNEL_RUNS, NotificationManager.IMPORTANCE_DEFAULT)
          .setName("Finished runs")
          .setDescription("When Hermes finishes or hits an error while the app is closed")
          .build(),
        NotificationChannelCompat.Builder(CHANNEL_WORKING, NotificationManager.IMPORTANCE_LOW)
          .setName("Runs in progress")
          .setDescription("A run still going in a thread you left, with Stop")
          .build(),
      ),
    )
  }

  override fun prompt(n: PromptNotice) {
    shown[n.tag] = n
    val b = NotificationCompat.Builder(context, CHANNEL_PROMPTS)
      .setContentTitle(n.title)
      .setContentText(n.text)
      .setSubText(n.thread)
      .setCategory(if (n.kind == PromptNotice.Kind.Question) NotificationCompat.CATEGORY_MESSAGE else NotificationCompat.CATEGORY_REMINDER)
      .setPriority(NotificationCompat.PRIORITY_HIGH)
      .setContentIntent(open(n.sessionId, n.tag))
      .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
      .setPublicVersion(publicVersion())
    n.timeoutSeconds?.let { b.setTimeoutAfter(it * 1000) }
    when (n.kind) {
      PromptNotice.Kind.Approval -> approval(b, n)
      PromptNotice.Kind.Question -> question(b, n)
      PromptNotice.Kind.Other -> b.setStyle(NotificationCompat.BigTextStyle().bigText(n.text))
    }
    post(n.tag, b)
  }

  private fun approval(b: NotificationCompat.Builder, n: PromptNotice) {
    val command = SpannableStringBuilder(n.text).apply {
      setSpan(TypefaceSpan("monospace"), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    b.setContentText(command).setStyle(NotificationCompat.BigTextStyle().bigText(command))
    // Each opens the biometric prompt; nothing is sent without it.
    if ("once" in n.choices) b.addAction(approvalAction(n, "once", "Allow once", R.drawable.ic_check))
    if ("session" in n.choices) b.addAction(approvalAction(n, "session", "Allow in thread", R.drawable.ic_check_circle))
    b.addAction(approvalAction(n, "deny", "Deny", R.drawable.ic_close))
  }

  private fun approvalAction(n: PromptNotice, choice: String, label: String, icon: Int): NotificationCompat.Action {
    val intent = Intent(context, ApprovalActivity::class.java)
      .putExtra(ApprovalActivity.EXTRA_TAG, n.tag)
      .putExtra(ApprovalActivity.EXTRA_SESSION_ID, n.sessionId)
      .putExtra(ApprovalActivity.EXTRA_PROMPT_ID, n.promptId)
      .putExtra(ApprovalActivity.EXTRA_GENERATION, n.generation)
      .putExtra(ApprovalActivity.EXTRA_COMMAND, n.text)
      .putExtra(ApprovalActivity.EXTRA_CHOICES, n.choices.toTypedArray())
      .putExtra(ApprovalActivity.EXTRA_CHOICE, choice)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val pending = PendingIntent.getActivity(context, (n.tag + choice).hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    return NotificationCompat.Action.Builder(icon, label, pending)
      .setAuthenticationRequired(true)
      .setSemanticAction(if (choice == "deny") NotificationCompat.Action.SEMANTIC_ACTION_DELETE else NotificationCompat.Action.SEMANTIC_ACTION_NONE)
      .setShowsUserInterface(true)
      .build()
  }

  private fun question(b: NotificationCompat.Builder, n: PromptNotice) {
    b.setStyle(
      NotificationCompat.MessagingStyle(you)
        .setConversationTitle(n.thread)
        .addMessage(n.text, System.currentTimeMillis(), hermes),
    )
    val buttons = n.choices.size in 1..2
    if (buttons) n.choices.forEach { b.addAction(answerAction(n, it)) }
    val input = RemoteInput.Builder(AnswerReceiver.KEY_REPLY)
      .setLabel("Answer Hermes")
      .apply { if (!buttons && n.choices.isNotEmpty()) setChoices(n.choices.take(MAX_CHIPS).toTypedArray()) }
      .build()
    val reply = PendingIntent.getBroadcast(
      context,
      (n.tag + "reply").hashCode(),
      answerIntent(n),
      // The reply's text is filled in by the system, so this one must stay mutable.
      PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    b.addAction(
      NotificationCompat.Action.Builder(R.drawable.ic_reply, "Reply", reply)
        .addRemoteInput(input)
        .setAllowGeneratedReplies(false)
        .setAuthenticationRequired(true)
        .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
        .build(),
    )
  }

  private fun answerAction(n: PromptNotice, choice: String): NotificationCompat.Action {
    val pending = PendingIntent.getBroadcast(
      context,
      (n.tag + "choice:" + choice).hashCode(),
      answerIntent(n).putExtra(AnswerReceiver.EXTRA_ANSWER, choice),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    return NotificationCompat.Action.Builder(R.drawable.ic_check, choice.take(MAX_LABEL), pending)
      .setAuthenticationRequired(true)
      .build()
  }

  private fun answerIntent(n: PromptNotice) = Intent(context, AnswerReceiver::class.java)
    .putExtra(AnswerReceiver.EXTRA_TAG, n.tag)
    .putExtra(AnswerReceiver.EXTRA_SESSION_ID, n.sessionId)
    .putExtra(AnswerReceiver.EXTRA_PROMPT_ID, n.promptId)
    .putExtra(AnswerReceiver.EXTRA_GENERATION, n.generation)

  /** An answer from the notification went through: it says so briefly, then goes. */
  fun answered(tag: String, what: String) {
    val n = shown.remove(tag)
    post(
      tag,
      NotificationCompat.Builder(context, CHANNEL_PROMPTS)
        .setContentTitle(n?.title ?: "Hermes")
        .setContentText(what)
        .setSubText(n?.thread)
        .apply { n?.let { setContentIntent(open(it.sessionId, it.tag)) } }
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setPublicVersion(publicVersion())
        .setTimeoutAfter(ANSWERED_MS)
        .setSilent(true),
    )
  }

  /** An answer from the notification failed: the prompt comes back, its buttons too, saying why. */
  fun answerFailed(tag: String, why: String) {
    val n = shown[tag] ?: return
    prompt(n.copy(title = why))
    shown[tag] = n
  }

  override fun runEnded(n: RunNotice) {
    val b = NotificationCompat.Builder(context, CHANNEL_RUNS)
      .setContentTitle(n.title)
      .setContentText(n.text)
      .setSubText(n.thread)
      .setCategory(if (n.preview != null) NotificationCompat.CATEGORY_MESSAGE else NotificationCompat.CATEGORY_STATUS)
      .setGroup(GROUP_RUNS)
      .addExtras(android.os.Bundle().apply { putString(EXTRA_THREAD_READ, n.sessionId) })
      .setContentIntent(open(n.sessionId, n.tag))
      .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
      .setPublicVersion(publicVersion(CHANNEL_RUNS, if (n.failed) "Hermes ran into an error" else "Hermes finished"))
    if (n.preview != null) {
      b.setStyle(
        NotificationCompat.MessagingStyle(you)
          .setConversationTitle(n.thread)
          .addMessage(n.preview, System.currentTimeMillis(), hermes),
      )
    }
    b.addAction(replyAction(n.tag, n.sessionId, ThreadReceiver.ACTION_REPLY, if (n.failed) "Try again" else "Reply", "Message Hermes"))
    post(n.tag, b)
  }

  /**
   * A run still going in a thread the user left: Android 16 promotes it to a Live Update, a chip
   * in the status bar with the time it's been running, and it has Stop.
   */
  override fun working(sessionId: String, title: String?, since: Long, note: String?) {
    if (push?.ready == false) return
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
    val tag = runTag(sessionId)
    working[sessionId] = Working(title, since)
    val stop = PendingIntent.getBroadcast(
      context,
      (tag + "stop").hashCode(),
      Intent(context, ThreadReceiver::class.java).setAction(ThreadReceiver.ACTION_STOP)
        .putExtra(ThreadReceiver.EXTRA_TAG, tag)
        .putExtra(ThreadReceiver.EXTRA_SESSION_ID, sessionId),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    val n = Notification.Builder(context, CHANNEL_WORKING)
      .setSmallIcon(R.drawable.ic_turtle)
      .setContentTitle(note ?: "Hermes is working")
      .setContentText(title?.takeIf { it.isNotBlank() } ?: "Tap to watch it.")
      .setStyle(Notification.ProgressStyle().setProgressIndeterminate(true))
      .setOngoing(true)
      // What setRequestPromotedOngoing (API 36.1) sets; 36.0 reads the same extra.
      .addExtras(Bundle().apply { putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true) })
      .setShortCriticalText("Hermes")
      .setWhen(since)
      .setShowWhen(true)
      .setUsesChronometer(true)
      .setOnlyAlertOnce(true)
      .setCategory(Notification.CATEGORY_PROGRESS)
      .setTimeoutAfter(WORKING_MS)
      .setContentIntent(open(sessionId, tag))
      .setVisibility(Notification.VISIBILITY_PRIVATE)
      .setPublicVersion(
        Notification.Builder(context, CHANNEL_WORKING).setSmallIcon(R.drawable.ic_turtle)
          .setContentTitle("Hermes is working").build(),
      )
      .addAction(Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_stop_filled), "Stop", stop).build())
      .build()
    manager.notify(tag, ID, n)
  }

  /**
   * A pinned tracker, on the lock screen: Android 16's progress style, a segment per step (or one
   * bar for a percentage), promoted to a Live Update while it runs. Concluded, it says so and goes.
   */
  override fun progress(t: io.github.rashkash103.hermes.data.Tracker) {
    if (push?.ready == false) return
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
    val tag = progressTag(t.ref)
    val notice = progressNotification(t, tag, private = true)
      .setPublicVersion(progressNotification(t, tag, private = false).build())
      .build()
    manager.notify(tag, ID, notice)
  }

  override fun clearProgress(ref: String) = manager.cancel(progressTag(ref), ID)

  private fun progressNotification(t: io.github.rashkash103.hermes.data.Tracker, tag: String, private: Boolean): Notification.Builder {
    val waiting = t.status == io.github.rashkash103.hermes.data.Tracker.Status.Waiting || t.status == io.github.rashkash103.hermes.data.Tracker.Status.Paused
    val accent = if (waiting) AMBER else BLUE
    val style = Notification.ProgressStyle().setStyledByProgress(true)
    val counted = t.steps.filter { it.state != io.github.rashkash103.hermes.data.Tracker.StepState.Skipped }
    if (t.percent == null && counted.isNotEmpty()) {
      // A segment per step, each STEP long, so the bar's end lands where the steps say.
      counted.forEach { step ->
        val failed = step.state == io.github.rashkash103.hermes.data.Tracker.StepState.Failed
        style.addProgressSegment(Notification.ProgressStyle.Segment(STEP).setColor(if (failed) FAILED else accent))
      }
      style.setProgress((t.fraction * counted.size * STEP).toInt())
    } else {
      style.addProgressSegment(Notification.ProgressStyle.Segment(100).setColor(accent))
      style.setProgress((t.fraction * 100).toInt())
    }
    val running = !t.status.concluded
    val title = if (private) t.title else "Hermes"
    val text = if (private) {
      io.github.rashkash103.hermes.ui.progress.trackerLine(t)
    } else {
      listOfNotNull(t.status.label, t.position).joinToString(" · ")
    }
    val b = Notification.Builder(context, CHANNEL_WORKING)
      .setSmallIcon(R.drawable.ic_turtle)
      .setContentTitle(title)
      .setContentText(text)
      .setStyle(style)
      .setOnlyAlertOnce(true)
      .setCategory(Notification.CATEGORY_PROGRESS)
      .setColor(accent)
      .setVisibility(Notification.VISIBILITY_PRIVATE)
      .setShortCriticalText(if (waiting) "Waiting" else "${(t.fraction * 100).toInt()}%")
    if (running) {
      b.setOngoing(true).addExtras(Bundle().apply { putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true) })
    } else {
      b.setTimeoutAfter(CONCLUDED_MS).setAutoCancel(true)
    }
    t.sessionId?.let { b.setContentIntent(open(it, tag)) }
    return b
  }

  override fun notWorking(sessionId: String) {
    working.remove(sessionId)
    manager.cancel(runTag(sessionId), ID)
  }

  override fun read(sessionId: String) {
    manager.activeNotifications.filter { it.notification.extras.getString(EXTRA_THREAD_READ) == sessionId }.forEach { clear(it.tag) }
  }

  /** Stop from the notification didn't go through: it stays, saying so. */
  fun stopFailed(sessionId: String, why: String) {
    val w = working[sessionId] ?: return
    working(sessionId, w.title, w.since, why)
  }

  /** A reply from a finished run's notification went out: a new run starts. */
  fun replySent(tag: String, sessionId: String, text: String) {
    note(tag, sessionId, "Sent", text)
    working(sessionId, working[sessionId]?.title, System.currentTimeMillis(), null)
  }

  /** A reply didn't go out. */
  fun replyFailed(tag: String, sessionId: String, why: String) = note(tag, sessionId, why, "Open Hermes to try again.", timeout = null)

  private fun note(tag: String, sessionId: String, title: String, text: String, timeout: Long? = ANSWERED_MS) = post(
    tag,
    NotificationCompat.Builder(context, CHANNEL_RUNS)
      .setContentTitle(title)
      .setContentText(text)
      .setContentIntent(open(sessionId, tag))
      .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
      .setPublicVersion(publicVersion(CHANNEL_RUNS, "Hermes"))
      .apply { timeout?.let { setTimeoutAfter(it) } }
      .setSilent(true),
  )

  private fun replyAction(tag: String, sessionId: String, action: String, label: String, hint: String): NotificationCompat.Action {
    val pending = PendingIntent.getBroadcast(
      context,
      (tag + action).hashCode(),
      Intent(context, ThreadReceiver::class.java).setAction(action)
        .putExtra(ThreadReceiver.EXTRA_TAG, tag)
        .putExtra(ThreadReceiver.EXTRA_SESSION_ID, sessionId),
      // The system fills in the reply's text, so this one must stay mutable.
      PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    return NotificationCompat.Action.Builder(R.drawable.ic_reply, label, pending)
      .addRemoteInput(RemoteInput.Builder(ThreadReceiver.KEY_TEXT).setLabel(hint).build())
      .setAllowGeneratedReplies(false)
      .setAuthenticationRequired(true)
      .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
      .build()
  }

  override fun clear(tag: String) {
    // After a direct reply Android keeps the notification and ignores a cancel until the app
    // posts an update (lifetime extension), so a replied-to one is updated and times out.
    if (replied.remove(tag)) {
      answered(tag, "Answered")
    } else {
      shown.remove(tag)
      manager.cancel(tag, ID)
    }
  }

  /** The user replied to [tag] from the shade; see [clear]. */
  fun repliedTo(tag: String) {
    replied += tag
  }

  private fun publicVersion(channel: String = CHANNEL_PROMPTS, title: String = "Hermes is waiting for you") =
    NotificationCompat.Builder(context, channel)
      .setSmallIcon(R.drawable.ic_turtle)
      .setContentTitle(title)
      .setContentText("Unlock to see it.")
      .build()

  private fun post(tag: String, builder: NotificationCompat.Builder) {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
    builder.setSmallIcon(R.drawable.ic_turtle).setAutoCancel(true).setOnlyAlertOnce(true)
    manager.notify(tag, ID, builder.build())
  }

  private fun open(sessionId: String, tag: String): PendingIntent = PendingIntent.getActivity(
    context,
    tag.hashCode(),
    Intent(context, MainActivity::class.java)
      .setAction(ACTION_OPEN_THREAD)
      .putExtra(EXTRA_SESSION_ID, sessionId)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
  )

  companion object {
    /** On a finished run's notification: the thread that, once read, takes it down. */
    private const val EXTRA_THREAD_READ = "hermes.thread.read"
    const val CHANNEL_PROMPTS = "prompts"
    const val CHANNEL_RUNS = "runs"
    const val CHANNEL_WORKING = "working"
    private const val STEP = 12
    private const val CONCLUDED_MS = 30 * 60_000L
    private const val AMBER = 0xFFB07A00.toInt()
    private const val BLUE = 0xFF00668A.toInt()
    private const val FAILED = 0xFFBA1A1A.toInt()
    const val ACTION_OPEN_THREAD = "io.github.rashkash103.hermes.OPEN_THREAD"
    const val EXTRA_SESSION_ID = "session_id"
    private const val GROUP_RUNS = "runs"
    private const val ID = 1
    private const val MAX_CHIPS = 5
    private const val MAX_LABEL = 24
    private const val ANSWERED_MS = 4_000L
    private const val WORKING_MS = 2 * 60 * 60 * 1000L
  }
}
