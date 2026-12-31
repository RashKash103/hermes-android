package io.github.rashkash103.hermes.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.ui.threads.MoveToFolderContent
import io.github.rashkash103.hermes.ui.threads.FolderDialog
import io.github.rashkash103.hermes.data.Usage
import io.github.rashkash103.hermes.data.Folder
import android.content.res.Configuration.UI_MODE_NIGHT_YES
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import io.github.rashkash103.hermes.core.auth.AuthMethod
import io.github.rashkash103.hermes.core.bridge.PairingInvite
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.data.GlobalState
import io.github.rashkash103.hermes.data.HermesDisplay
import io.github.rashkash103.hermes.data.HermesSkin
import io.github.rashkash103.hermes.data.Transcript
import io.github.rashkash103.hermes.core.bridge.DeviceInvite
import io.github.rashkash103.hermes.core.bridge.PairedDevice
import io.github.rashkash103.hermes.ui.settings.DevicesActions
import io.github.rashkash103.hermes.ui.thread.ApprovalAnswer
import io.github.rashkash103.hermes.data.InboxItem
import io.github.rashkash103.hermes.data.InboxState
import io.github.rashkash103.hermes.data.SlashCommand
import io.github.rashkash103.hermes.data.SlashCommands
import io.github.rashkash103.hermes.data.TranscriptItem
import io.github.rashkash103.hermes.ui.settings.DevicesScreen
import io.github.rashkash103.hermes.ui.settings.DevicesUiState
import io.github.rashkash103.hermes.ui.settings.InviteContent
import io.github.rashkash103.hermes.ui.settings.SettingsActions
import io.github.rashkash103.hermes.ui.settings.SettingsScreen
import io.github.rashkash103.hermes.ui.settings.SettingsUiState
import io.github.rashkash103.hermes.ui.pairing.PairingScreen
import io.github.rashkash103.hermes.ui.pairing.PairingUiState
import io.github.rashkash103.hermes.ui.preview.SampleThreads
import io.github.rashkash103.hermes.ui.signin.ChooseMethodScreen
import io.github.rashkash103.hermes.ui.signin.SignInScreen
import io.github.rashkash103.hermes.ui.signin.SignInUiState
import io.github.rashkash103.hermes.ui.theme.HermesTheme
import io.github.rashkash103.hermes.ui.thread.ModelConfirmDialog
import io.github.rashkash103.hermes.ui.thread.ModelPickerState
import io.github.rashkash103.hermes.ui.thread.ModelSheetContent
import io.github.rashkash103.hermes.ui.thread.ThreadScreen
import io.github.rashkash103.hermes.data.ModelRoute
import io.github.rashkash103.hermes.data.ModelSwitch
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import io.github.rashkash103.hermes.ui.thread.ThreadUiState
import io.github.rashkash103.hermes.ui.threads.ThreadListScreen
import io.github.rashkash103.hermes.ui.threads.ThreadListUiState
import io.github.rashkash103.hermes.data.ThreadSummary
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

/** Light and dark, phone sized. */
@Preview(name = "light", device = "spec:width=411dp,height=891dp", showSystemUi = false)
@Preview(name = "dark", device = "spec:width=411dp,height=891dp", uiMode = UI_MODE_NIGHT_YES)
annotation class PhonePreviews

/** Light and dark, an unfolded foldable's inner screen. */
@Preview(name = "light", device = "spec:width=841dp,height=701dp", showSystemUi = false)
@Preview(name = "dark", device = "spec:width=841dp,height=701dp", uiMode = UI_MODE_NIGHT_YES)
annotation class UnfoldedPreviews

/** An unfolded book-style foldable turned on its side and half folded: the hinge runs across. */
@PreviewTest
@Preview(name = "light", device = "spec:width=701dp,height=841dp", showSystemUi = false)
@Preview(name = "dark", device = "spec:width=701dp,height=841dp", uiMode = UI_MODE_NIGHT_YES)
@Composable
fun ThreadTabletop() = HermesTheme(dynamicColor = false) {
  ThreadScreen(
    ThreadUiState(SampleThreads.finished, ConnectionState.Connected), onSend = {}, onStop = {}, onAnswer = { _, _, _ -> }, onNewThread = {}, onDismissError = {}, onUnpair = {}, onBack = {},
    tabletopFold = 420.dp,
  )
}

@Composable
private fun Thread(state: ThreadUiState, text: String = "", attach: Boolean = false, find: String? = null) = HermesTheme(dynamicColor = false) {
  ThreadScreen(
    state, onSend = {}, onStop = {}, onAnswer = { _, _, _ -> }, onNewThread = {}, onDismissError = {}, onUnpair = {}, onBack = {},
    initialText = text,
    initialFind = find,
    events = if (attach) io.github.rashkash103.hermes.ui.thread.ThreadEventActions(onAttach = {}) else io.github.rashkash103.hermes.ui.thread.ThreadEventActions(),
  )
}

@Composable
private fun Pairing(state: PairingUiState) = HermesTheme(dynamicColor = false) {
  PairingScreen(state, onScanned = {}, onManual = { _, _ -> }, onConfirm = {}, onDismiss = {}, cameraAvailable = false)
}

@PreviewTest
@PhonePreviews
@Composable
fun ThreadRunning() = Thread(ThreadUiState(SampleThreads.running, ConnectionState.Connected))

@PreviewTest
@PhonePreviews
@Composable
fun ThreadFinished() = Thread(ThreadUiState(SampleThreads.finished, ConnectionState.Connected))

/** The bridge said Hermes is going down: a calm note, not a connection error. */
@PreviewTest
@PhonePreviews
@Composable
fun ThreadRestarting() = Thread(ThreadUiState(SampleThreads.finished, ConnectionState.Restarting))

/** Out of reach, on this phone's copy of the thread, kept two hours ago. */
@PreviewTest
@PhonePreviews
@Composable
fun ThreadOfflineCopy() = Thread(
  ThreadUiState(
    SampleThreads.finished.copy(cached = true, savedAt = System.currentTimeMillis() - 2 * 3_600_000L),
    ConnectionState.Waiting(kotlin.time.Duration.parse("8s"), "unreachable"),
  ),
)

/** Find in thread, on the newest of two matches. */
@PreviewTest
@PhonePreviews
@Composable
fun ThreadFind() = Thread(ThreadUiState(SampleThreads.finished, ConnectionState.Connected), find = "cache")

@PreviewTest
@PhonePreviews
@Composable
fun ThreadQuestion() = Thread(ThreadUiState(SampleThreads.question, ConnectionState.Connected))

@PreviewTest
@PhonePreviews
@Composable
fun ThreadApproval() = Thread(ThreadUiState(SampleThreads.approval, ConnectionState.Connected))

/** A change to a job: each field once, the prompt as the words that changed. */
@PreviewTest
@PhonePreviews
@Composable
fun ThreadApprovalRoutineEdit() = Thread(
  ThreadUiState(
    SampleThreads.approval.copy(
      items = SampleThreads.approval.items.dropLast(1) + TranscriptItem.Approval(
        "p3", "p3", 4, "<cronjob_manage> (change \"Morning digest\")",
        "Change \"Morning digest\": prompt: Every morning, read my unread email and calendar, summarize anything urgent, " +
          "list today's meetings with their times, and post the summary in this thread -> Every morning, read my unread " +
          "email, calendar and the local news, summarize anything urgent, list today's meetings with their times, and post " +
          "the summary in this thread; schedule: every day at 07:00 -> weekdays at 07:30; next run Mon Jan 04 07:30 EST\n" +
          "Why: you said \"add the news, and only on weekdays\"",
        listOf("once", "deny"), open = true, approvalKind = "schedule_edit",
      ),
    ),
    ConnectionState.Connected,
  ),
)

@PreviewTest
@PhonePreviews
@Composable
fun ThreadApprovalLongCommand() = Thread(
  ThreadUiState(
    SampleThreads.approval.copy(
      items = SampleThreads.approval.items.dropLast(1) + TranscriptItem.Approval(
        "p2", "p2", 3,
        "cd /srv/app && git pull --ff-only && docker compose build --pull web && docker compose up -d web && " +
          "docker image prune -f || echo \"prune failed; continuing\"",
        "Restart the web service", listOf("once", "deny"), open = true,
      ),
    ),
    ConnectionState.Connected,
  ),
)

@PreviewTest
@PhonePreviews
@Composable
fun ThreadApprovalSending() = Thread(
  ThreadUiState(SampleThreads.approval, ConnectionState.Connected, approvals = mapOf("p1" to ApprovalAnswer("once", sending = true))),
)

@PreviewTest
@PhonePreviews
@Composable
fun ThreadSudo() = Thread(
  ThreadUiState(
    SampleThreads.approval.copy(
      items = SampleThreads.approval.items.dropLast(1) +
        TranscriptItem.ValueRequest("r1", "srq-1", TranscriptItem.ValueRequest.Kind.Sudo, command = "apt install --yes cowsay"),
    ),
    ConnectionState.Connected,
  ),
)

@PreviewTest
@PhonePreviews
@Composable
fun ThreadSecret() = Thread(
  ThreadUiState(
    SampleThreads.approval.copy(
      items = SampleThreads.approval.items.dropLast(1) + TranscriptItem.ValueRequest(
        "r1", "srq-1", TranscriptItem.ValueRequest.Kind.Secret,
        envVar = "OPENWEATHER_API_KEY", prompt = "The weather tool needs an OpenWeather API key.",
      ),
    ),
    ConnectionState.Connected,
  ),
)

@PreviewTest
@PhonePreviews
@Composable
fun ThreadSteer() = Thread(ThreadUiState(SampleThreads.running, ConnectionState.Connected), text = "Keep the last two days of cache")

@PreviewTest
@PhonePreviews
@Composable
fun ThreadCommandPalette() = Thread(
  ThreadUiState(
    SampleThreads.finished,
    ConnectionState.Connected,
    commands = SlashCommands.APP + listOf(
      SlashCommand("status", "Show session info: model, tokens, working folder", SlashCommand.Kind.Hermes),
      SlashCommand("suggestions", "Ideas for jobs to schedule", SlashCommand.Kind.Hermes),
      SlashCommand("skills", "List skills", SlashCommand.Kind.Hermes),
      SlashCommand("ship-checklist", "Run the release checklist for a version", SlashCommand.Kind.Skill),
    ),
  ),
  text = "/s",
)

@Composable
private fun Subagent(running: Boolean) {
  val child = SampleThreads.child(running)
  HermesTheme(dynamicColor = false) {
    io.github.rashkash103.hermes.ui.thread.SubagentScreen(
      io.github.rashkash103.hermes.ui.thread.SubagentUiState(
        goal = "Check the changelog against the merged PRs",
        transcript = child.transcript().copy(running = running),
        running = running,
        loaded = true,
        connection = ConnectionState.Connected,
      ),
      onSteer = {}, onStop = {}, onDismissError = {}, onBack = {},
    )
  }
}

@PreviewTest
@PhonePreviews
@Composable
fun SubagentRunning() = Subagent(running = true)

@PreviewTest
@PhonePreviews
@Composable
fun SubagentFinished() = Subagent(running = false)

@PreviewTest
@PhonePreviews
@Composable
fun ThreadAttachments() = Thread(
  ThreadUiState(
    withModels,
    ConnectionState.Connected,
    models = ModelPickerState(SampleThreads.models),
    attachments = listOf(
      io.github.rashkash103.hermes.data.Attachment("a1", "boarding-pass.jpg", image = true, state = io.github.rashkash103.hermes.data.Attachment.State.Ready),
      io.github.rashkash103.hermes.data.Attachment("a2", "itinerary.pdf", image = false),
      io.github.rashkash103.hermes.data.Attachment("a3", "video.mp4", image = false, state = io.github.rashkash103.hermes.data.Attachment.State.Failed, error = "Files can be at most 20 MB"),
    ),
  ),
  text = "Add the flight to my calendar",
  attach = true,
)

@PreviewTest
@PhonePreviews
@Composable
fun ThreadCommandResult() = Thread(
  ThreadUiState(
    SampleThreads.finished.copy(
      items = SampleThreads.finished.items + TranscriptItem.CommandResult(
        "r1", "/status",
        "Session: 20261219_025244_c360e5ff\nModel: deepseek-chat (DeepSeek)\nTokens: 18,402 in · 2,113 out\nFolder: /srv/build",
      ) + TranscriptItem.CommandResult("r2", "/yolo", "That command can't run from the phone.", isError = true),
    ),
    ConnectionState.Connected,
  ),
)

@PreviewTest
@PhonePreviews
@Composable
fun ThreadOffline() = Thread(ThreadUiState(SampleThreads.finished, ConnectionState.Waiting(2.seconds, "closed")))

@PreviewTest
@PhonePreviews
@Composable
fun ThreadAgents() = Thread(ThreadUiState(SampleThreads.agents, ConnectionState.Connected))

@PreviewTest
@PhonePreviews
@Composable
fun ThreadCards() = Thread(ThreadUiState(SampleThreads.cards, ConnectionState.Connected))

@PreviewTest
@PhonePreviews
@Composable
fun ThreadReactions() = Thread(ThreadUiState(SampleThreads.reactions, ConnectionState.Connected))

@PreviewTest
@PhonePreviews
@Composable
fun ThreadEmpty() = Thread(ThreadUiState(Transcript("s1"), ConnectionState.Connected))

@PreviewTest
@PhonePreviews
@Composable
fun ThreadTemporary() = Thread(ThreadUiState(Transcript("s1"), ConnectionState.Connected, temporary = true))

@PreviewTest
@PhonePreviews
@Composable
fun ThreadNoReply() = Thread(
  ThreadUiState(
    Transcript(
      "s1",
      title = "Plan the garden",
      items = listOf(io.github.rashkash103.hermes.data.TranscriptItem.User("u1", "What should I plant in March?", rowId = 1)),
    ),
    ConnectionState.Connected,
  ),
)

@PreviewTest
@PhonePreviews
@Composable
fun PairingManual() = Pairing(PairingUiState())

@PreviewTest
@PhonePreviews
@Composable
fun PairingError() = Pairing(PairingUiState(error = "That code is wrong, expired, or already used."))

@PreviewTest
@PhonePreviews
@Composable
fun PairingConfirm() = Pairing(PairingUiState(invite = PairingInvite("https://hermes.example.ts.net", "ABCDE-FGHIJ")))

@Composable
private fun SignIn(state: SignInUiState) = HermesTheme(dynamicColor = false) {
  SignInScreen(
    state = state,
    title = "Sign in to hermes-bridge.example.com",
    subtitle = "The bridge asks you to sign in before this phone can pair.",
    secondaryLabel = "Cancel",
    onBrowser = {},
    onToken = {},
    onPassword = { _, _ -> },
    onSecondary = {},
  )
}

@PreviewTest
@PhonePreviews
@Composable
fun SignInBrowser() = SignIn(SignInUiState(method = AuthMethod.Oidc("https://auth.example.com/application/o/hermes", "app")))

@PreviewTest
@PhonePreviews
@Composable
fun SignInPassword() = SignIn(SignInUiState(method = AuthMethod.Basic, error = "The bridge didn't accept that sign-in. Check it and try again."))

@PreviewTest
@PhonePreviews
@Composable
fun SignInChooseMethod() = HermesTheme(dynamicColor = false) { ChooseMethodScreen("hermes-bridge.example.com", {}, {}) }

private val now = Instant.parse("2026-12-18T12:00:00Z")
private fun ago(minutes: Long) = (now.epochSecond - minutes * 60).toDouble()

private val sampleMain = ThreadSummary("dm", null, "good morning", "Your 10:00 with Sam moved to 10:30. Rain after 3pm.", ago(4), running = false, source = "matrix")
private val sampleThreads = listOf(
  ThreadSummary("s2", null, "Draft release notes for 1.4", "", ago(5), running = true, source = "gui"),
  ThreadSummary("s1", "Clean the build cache", "the runner disk is full", "Freed 18 GB from /var/cache/build.", ago(42), running = false, source = "gui", pinned = true),
  ThreadSummary("s3", "Garden plan", "plan the raised beds", "Here's a layout for three 4×8 beds.", ago(60 * 26), running = false, source = "cli", unread = true),
  ThreadSummary("s4", "Flight options to Lisbon", "find flights in March", "Three nonstop options under 600 EUR.", ago(60 * 24 * 12), running = false, source = "gui"),
)

@Composable
private fun Threads(state: ThreadListUiState) = HermesTheme(dynamicColor = false) {
  ThreadListScreen(
    state, now, onQueryChange = {}, onRefresh = {}, onLoadMore = {}, onOpen = { _, _ -> }, onNewThread = {},
    onDismissError = {}, onUnpair = {}, onCall = {},
  )
}

@PreviewTest
@PhonePreviews
@Composable
fun ThreadListInbox() = Threads(
  ThreadListUiState(
    sampleMain, sampleThreads, loading = false, connection = ConnectionState.Connected,
    inbox = InboxState(
      listOf(
        InboxItem("p1", "s2", "approval", null, "Clean up the build cache", "rm -rf /var/cache/build/*"),
        InboxItem("p2", "s3", "clarify", null, "Release notes", "Which branch should I tag?"),
        InboxItem("srq-1", "s4", "sudo", null, "Upgrade packages"),
      ),
    ),
  ),
)

@PreviewTest
@PhonePreviews
@Composable
fun LibraryGrid() = HermesTheme(dynamicColor = false) {
  val now = java.time.Instant.parse("2026-12-19T17:00:00Z")
  fun a(id: String, title: String, kind: io.github.rashkash103.hermes.ui.artifacts.ArtifactKind, version: Int, hoursAgo: Long, owner: String? = null) =
    io.github.rashkash103.hermes.data.ArtifactSummary(
      id, io.github.rashkash103.hermes.data.PinRepository.refOf("tool:$id"), title, kind, version, now.minusSeconds(hoursAgo * 3600), owner,
    )
  io.github.rashkash103.hermes.ui.library.LibraryScreen(
    io.github.rashkash103.hermes.ui.library.LibraryUiState(
      artifacts = listOf(
        a("releases", "Releases", io.github.rashkash103.hermes.ui.artifacts.ArtifactKind.Dashboard, 14, 2, "release-tracker"),
        a("garden", "Garden plan for spring", io.github.rashkash103.hermes.ui.artifacts.ArtifactKind.Markdown, 3, 5),
        a("deploy", "How a deploy reaches the cluster", io.github.rashkash103.hermes.ui.artifacts.ArtifactKind.Mermaid, 1, 26),
        a("spend", "Cloud spend by month", io.github.rashkash103.hermes.ui.artifacts.ArtifactKind.VegaLite, 2, 50),
        a("pulse", "Pipeline pulse", io.github.rashkash103.hermes.ui.artifacts.ArtifactKind.Dashboard, 6, 80),
        a("reading", "Reading list", io.github.rashkash103.hermes.ui.artifacts.ArtifactKind.Csv, 1, 200),
        a("old", "Last year's trip", io.github.rashkash103.hermes.ui.artifacts.ArtifactKind.Markdown, 1, 900).copy(archived = true),
      ),
      pinned = setOf(io.github.rashkash103.hermes.data.PinRepository.refOf("tool:releases")),
      shelf = io.github.rashkash103.hermes.data.PictureShelf(
        true,
        listOf(
          io.github.rashkash103.hermes.data.Picture("p_0000000000000001", "A turtle reading by a lamp", io.github.rashkash103.hermes.data.PictureShape.Landscape, null),
          io.github.rashkash103.hermes.data.Picture("p_0000000000000002", "Tomatoes on a fence", io.github.rashkash103.hermes.data.PictureShape.Square, null),
          io.github.rashkash103.hermes.data.Picture("p_0000000000000003", "A lighthouse at dusk", io.github.rashkash103.hermes.data.PictureShape.Portrait, null),
        ),
      ),
      pictureImages = mapOf(
        "p_0000000000000001" to gradient(160, 90, 0xFF2E7D6B.toInt(), 0xFFF2C14E.toInt()),
        "p_0000000000000002" to gradient(90, 90, 0xFFC0392B.toInt(), 0xFF7BB661.toInt()),
      ),
    ),
    onRefresh = {},
    onTogglePin = {},
    now = now,
  )
}

/** A two-colour gradient standing in for a picture Hermes made. */
private fun gradient(w: Int, h: Int, from: Int, to: Int): androidx.compose.ui.graphics.ImageBitmap {
  val bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
  android.graphics.Canvas(bitmap).drawPaint(
    android.graphics.Paint().apply { shader = android.graphics.LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), from, to, android.graphics.Shader.TileMode.CLAMP) },
  )
  return bitmap.asImageBitmap()
}

/** Making a picture: the sheet while Hermes draws. */
@PreviewTest
@PhonePreviews
@Composable
fun MakePictureDrawing() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface {
    io.github.rashkash103.hermes.ui.library.MakePictureForm(making = true, onMake = { _, _ -> }, startPrompt = "A turtle reading by a lamp, warm light, pixel art")
  }
}

@PreviewTest
@PhonePreviews
@Composable
fun ThreadListBanners() = Threads(
  ThreadListUiState(
    sampleMain, sampleThreads, loading = false, connection = ConnectionState.Connected,
    global = GlobalState(
      setupError = "no model provider is configured",
      challengeUrl = "https://portal.example/check",
      display = HermesDisplay(running = true, heldByHuman = false),
      providerAuth = mapOf(
        "openai-codex" to io.github.rashkash103.hermes.data.ProviderAuth("openai-codex", "OpenAI Codex", true, "refresh_rejected", "hermes auth add openai-codex"),
      ),
    ),
  ),
)

/** Searching: a title match, then what was said in other threads, matches in bold. */
@PreviewTest
@PhonePreviews
@Composable
fun ThreadListSearch() = Threads(
  ThreadListUiState(
    sampleMain, sampleThreads.take(1), query = "tomatoes", loading = false, connection = ConnectionState.Connected,
    messageHits = listOf(
      io.github.rashkash103.hermes.data.MessageHit(12, "s7", "Garden plan", false, "Plant the >>>tomatoes<<< by the south fence, they love the afternoon sun.", null),
      io.github.rashkash103.hermes.data.MessageHit(30, "s8", "Weekend shopping", true, "and a bag of compost for the >>>tomatoes<<<", null),
    ),
  ),
)

private val aresSkin = HermesSkin("ares", mapOf("primary" to "#C0392B"), emptyMap(), mapOf("primary" to "#FF8A80"))

@PreviewTest
@PhonePreviews
@Composable
fun Settings() = HermesTheme(dynamicColor = false) {
  SettingsScreen(SettingsUiState(useHermesColors = true, skin = aresSkin, bridgeUrl = "https://hermes-bridge.example.com"), null, SettingsActions())
}

@PreviewTest
@PhonePreviews
@Composable
fun SettingsNoSkin() = HermesTheme(dynamicColor = false) {
  SettingsScreen(SettingsUiState(bridgeUrl = "https://hermes-bridge.example.com"), null, SettingsActions(), assistant = false)
}

/** All of Settings, down to About's versions: a release build with a newer app out, and a bridge behind. */
@PreviewTest
@Preview(name = "light", device = "spec:width=411dp,height=2500dp")
@Composable
fun SettingsAbout() = HermesTheme(dynamicColor = false) {
  SettingsScreen(
    SettingsUiState(
      bridgeUrl = "https://hermes-bridge.example.com",
      versions = io.github.rashkash103.hermes.data.Versions("0.1.22", "v0.1.20", null),
      canUpdate = true,
      updates = previewUpdates(),
    ),
    null,
    SettingsActions(),
  )
}

@PreviewTest
@PhonePreviews
@Composable
fun SettingsClientCertificate() = HermesTheme(dynamicColor = false) {
  SettingsScreen(SettingsUiState(bridgeUrl = "https://hermes-bridge.example.com"), null, SettingsActions(), certificate = {
    io.github.rashkash103.hermes.ui.settings.ClientCertificateRow("my-phone", {}, {}, {}, androidx.compose.ui.Modifier.padding(bottom = 16.dp))
  })
}

/** The running thread in the colours of Hermes' "ares" skin. */
@PreviewTest
@PhonePreviews
@Composable
fun ThreadHermesColors() {
  val dark = androidx.compose.foundation.isSystemInDarkTheme()
  HermesTheme(dynamicColor = false, seed = androidx.compose.ui.graphics.Color(android.graphics.Color.parseColor(aresSkin.accent(dark)))) {
    ThreadScreen(ThreadUiState(SampleThreads.agents, ConnectionState.Connected), onSend = {}, onStop = {}, onAnswer = { _, _, _ -> }, onNewThread = {}, onDismissError = {}, onUnpair = {}, onBack = {})
  }
}

@PreviewTest
@PhonePreviews
@Composable
fun ThreadList() = Threads(ThreadListUiState(sampleMain, sampleThreads, loading = false, connection = ConnectionState.Connected))

/** Main and a thread working, another waiting on the user. */
@PreviewTest
@PhonePreviews
@Composable
fun ThreadListWorking() = Threads(
  ThreadListUiState(
    sampleMain, sampleThreads, loading = false, connection = ConnectionState.Connected,
    activity = mapOf(
      "dm" to io.github.rashkash103.hermes.data.ThreadActivity.Working,
      "s1" to io.github.rashkash103.hermes.data.ThreadActivity.Waiting,
    ),
  ),
)

/**
 * Unfolded: the list beside the open thread, at the widths the list-detail scene gives them (a
 * 360dp list pane and a 24dp spacer), with the open thread selected in the list.
 */
@PreviewTest
@UnfoldedPreviews
@Composable
fun UnfoldedListDetail() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface { UnfoldedPanes() }
}

@Composable
private fun UnfoldedPanes() {
  androidx.compose.foundation.layout.Row(androidx.compose.ui.Modifier.fillMaxSize()) {
    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.width(360.dp)) {
      ThreadListScreen(
        ThreadListUiState(sampleMain, sampleThreads, loading = false, connection = ConnectionState.Connected),
        now, onQueryChange = {}, onRefresh = {}, onLoadMore = {}, onOpen = { _, _ -> }, onNewThread = {},
        onDismissError = {}, onUnpair = {}, selectedId = "s1",
      )
    }
    androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.width(24.dp))
    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.weight(1f)) {
      ThreadScreen(
        ThreadUiState(SampleThreads.finished, ConnectionState.Connected),
        onSend = {}, onStop = {}, onAnswer = { _, _, _ -> }, onNewThread = {}, onDismissError = {}, onUnpair = {}, onBack = {},
      )
    }
  }
}

/** A thread hidden from Recent, with the Hidden section opened to show it. */
@PreviewTest
@PhonePreviews
@Composable
fun ThreadListHidden() = Threads(
  ThreadListUiState(sampleMain, sampleThreads, loading = false, connection = ConnectionState.Connected, hidden = setOf("s3", "s4"), showHidden = true),
)

@PreviewTest
@PhonePreviews
@Composable
fun ThreadListNoMatches() = Threads(ThreadListUiState(null, emptyList(), query = "invoice", loading = false, connection = ConnectionState.Connected))

@PreviewTest
@PhonePreviews
@Composable
fun ThreadMain() = Thread(ThreadUiState(SampleThreads.finished, ConnectionState.Connected, isMain = true))

@PreviewTest
@PhonePreviews
@Composable
fun ThreadThinking() = Thread(ThreadUiState(SampleThreads.thinking, ConnectionState.Connected))

private val withModels = SampleThreads.finished.copy(
  model = ModelRoute("claude-sonnet-5-5", "anthropic", "high"),
  usage = Usage("claude-sonnet-5-5", 52_000, 3_000, 0, 55_000, 4, 55_000, 200_000, 27, null, 0.42),
)

@PreviewTest
@PhonePreviews
@Composable
fun ThreadModelPill() = Thread(ThreadUiState(withModels, ConnectionState.Connected, models = ModelPickerState(SampleThreads.models)))

@PreviewTest
@PhonePreviews
@Composable
fun ModelSheet() = HermesTheme(dynamicColor = false) {
  Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
    ModelSheetContent(SampleThreads.models, ModelRoute("claude-sonnet-5-5", "anthropic", "high"), onPick = {}, onEffort = {})
  }
}

@PreviewTest
@PhonePreviews
@Composable
fun ModelSheetStarred() = HermesTheme(dynamicColor = false) {
  Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
    val star = SampleThreads.models.providers.last().models.first()
    ModelSheetContent(
      SampleThreads.models, ModelRoute("claude-sonnet-5-5", "anthropic", "high"), onPick = {}, onEffort = {},
      starred = setOf(io.github.rashkash103.hermes.data.StarredModels.key(star)),
    )
  }
}

@PreviewTest
@PhonePreviews
@Composable
fun ModelConfirm() = HermesTheme(dynamicColor = false) {
  ModelConfirmDialog(
    ModelSwitch.NeedsConfirmation(
      "claude-opus-5-5", "anthropic", "",
      listOf("Higher cost" to "claude-opus-5-5 costs $5.00 in and $25.00 out per million tokens, more than the current model."),
      "token",
    ),
    onConfirm = {}, onDismiss = {},
  )
}

private val sampleFolders = listOf(
  Folder("p_work", "Work", "#4F6BED", 2),
  Folder("p_garden", "Garden", "#1E9E75", 1),
  Folder("p_reading", "Reading list", null, 0),
)

@PreviewTest
@PhonePreviews
@Composable
fun ThreadListFolder() = Threads(
  ThreadListUiState(
    sampleMain, sampleThreads, loading = false, connection = ConnectionState.Connected,
    folders = sampleFolders, folderId = "p_work", folderThreads = sampleThreads.take(2),
  ),
)

@PreviewTest
@PhonePreviews
@Composable
fun FolderEdit() = HermesTheme(dynamicColor = false) {
  FolderDialog(sampleFolders[0], onConfirm = { _, _ -> }, onDismiss = {})
}

@PreviewTest
@PhonePreviews
@Composable
fun MoveToFolder() = HermesTheme(dynamicColor = false) {
  Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
    MoveToFolderContent("Garden plan", sampleFolders, current = "p_garden", onPick = {}, onNewFolder = {}, onArchive = {}, onHide = {}, onRename = {}, onPin = {}, onMarkUnread = {})
  }
}

private val previewNow = Instant.parse("2026-12-18T18:00:00Z")

@PreviewTest
@PhonePreviews
@Composable
fun Devices() = HermesTheme(dynamicColor = false) {
  DevicesScreen(
    DevicesUiState(
      listOf(
        PairedDevice("d1", "Pixel 9 Pro Fold", "2026-06-01T12:00:00Z", "2026-12-18T17:58:00Z", "fcm", thisDevice = true),
        PairedDevice("d2", "Pixel 8", "2025-11-01T12:00:00Z", "2026-12-11T09:00:00Z", "unifiedpush"),
        PairedDevice("d3", "Tablet", "2026-03-01T12:00:00Z", "2026-12-18T15:00:00Z", "none"),
      ),
    ),
    {},
    DevicesActions(),
    now = previewNow,
  )
}

@PreviewTest
@PhonePreviews
@Composable
fun DeviceInviteSheet() = HermesTheme(dynamicColor = false) {
  Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
    InviteContent(
      DeviceInvite(
        "K7PQR-M4XTZ",
        "hermesbridge://pair?v=1&url=https%3A%2F%2Fhermes-bridge.example.com&code=K7PQR-M4XTZ",
        "2026-12-18T18:10:00Z",
      ),
      // Fixed, so CI's time zone renders the same expiry.
      zone = java.time.ZoneOffset.UTC,
    )
  }
}


@PreviewTest
@PhonePreviews
@Composable
fun ThreadListMemory() = Threads(
  ThreadListUiState(
    sampleMain, sampleThreads, loading = false, connection = ConnectionState.Connected,
    inbox = InboxState(listOf(InboxItem("p1", "s2", "approval", null, "Clean up the build cache", "rm -rf /var/cache/build/*"))),
    memoryPending = 2,
  ),
)

private val sampleWrites = listOf(
  io.github.rashkash103.hermes.core.bridge.MemoryWrite(
    "a1b2c3d4", target = "user", createdAt = ago(3),
    ops = listOf(io.github.rashkash103.hermes.core.bridge.MemoryOp("add", content = "Prefers window seats, and flies out of Lisbon (LIS).")),
  ),
  io.github.rashkash103.hermes.core.bridge.MemoryWrite(
    "b2c3d4e5", target = "memory", origin = "background_review", createdAt = ago(60 * 5),
    ops = listOf(
      io.github.rashkash103.hermes.core.bridge.MemoryOp("replace", content = "The build box's cache lives on /mnt/fast/cache.", oldText = "cache", entry = "The build box's cache lives on /var/cache/build."),
      io.github.rashkash103.hermes.core.bridge.MemoryOp("remove", oldText = "Sam", entry = "Weekly sync with Sam on Mondays at 10:00."),
    ),
  ),
)

@PreviewTest
@PhonePreviews
@Composable
fun MemoryReviewList() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.memory.MemoryScreen(
    io.github.rashkash103.hermes.ui.memory.MemoryUiState(
      io.github.rashkash103.hermes.data.MemoryReviewState(
        sampleWrites, loaded = true, busy = setOf("b2c3d4e5"),
        problems = mapOf("a1b2c3d4" to io.github.rashkash103.hermes.data.MemoryProblem(stale = true, reason = "Entry changed since it was staged")),
      ),
    ),
    onBack = {}, onRefresh = {}, onRemember = {}, onDiscard = {}, now = now,
  )
}

@PreviewTest
@PhonePreviews
@Composable
fun ArchivedThreads() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.threads.ArchivedScreen(
    io.github.rashkash103.hermes.ui.threads.ArchivedUiState(
      threads = listOf(
        io.github.rashkash103.hermes.data.ThreadSummary("a1", "Lisbon trip", "Plan four days in Lisbon", "", ago(26), false, "tui"),
        io.github.rashkash103.hermes.data.ThreadSummary("a2", "Fix the build cache", "Why is CI slow?", "", ago(30), false, "tui"),
        io.github.rashkash103.hermes.data.ThreadSummary("a3", null, "What's a good sourdough hydration?", "", ago(200), false, "tui"),
      ),
      busy = setOf("a2"),
    ),
    now = now, onBack = {}, onRefresh = {}, onOpen = {}, onUnarchive = {}, onDelete = {},
  )
}

@PreviewTest
@PhonePreviews
@Composable
fun MemoryReviewEmpty() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.memory.MemoryScreen(
    io.github.rashkash103.hermes.ui.memory.MemoryUiState(io.github.rashkash103.hermes.data.MemoryReviewState(loaded = true)),
    onBack = {}, onRefresh = {}, onRemember = {}, onDiscard = {}, now = now,
  )
}

@PreviewTest
@PhonePreviews
@Composable
fun ThreadOutbox() = Thread(
  ThreadUiState(
    SampleThreads.finished,
    ConnectionState.Waiting(kotlin.time.Duration.parse("8s"), "disconnected"),
    outbox = listOf(
      io.github.rashkash103.hermes.data.OutboxItem("out_a1", SampleThreads.finished.sessionId, "Try again with sudo, please", 1, error = "Hermes refused it"),
      io.github.rashkash103.hermes.data.OutboxItem("out_b2", SampleThreads.finished.sessionId, "And clear the npm cache too", 2),
    ),
  ),
)

/** A delegation after its turn: one child in the background with Stop, one ended unseen, one failed. */
@PreviewTest
@Preview(widthDp = 411, heightDp = 360)
@Preview(widthDp = 411, heightDp = 360, uiMode = UI_MODE_NIGHT_YES)
@Composable
fun SubagentsBackground() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
    io.github.rashkash103.hermes.ui.components.SubagentsCard(
      TranscriptItem.Subagents(
        "sub-d1",
        listOf(
          io.github.rashkash103.hermes.data.Subagent(
            "a", null, "Watch the nightly deploy and report back", 0, 3, "running",
            tools = listOf("terminal  kubectl rollout status deploy/api"), openable = true, background = true,
          ),
          io.github.rashkash103.hermes.data.Subagent("b", null, "Summarise yesterday's alerts", 1, 3, "ended", openable = true),
          io.github.rashkash103.hermes.data.Subagent(
            "c", null, "Run the load test", 2, 3, "timeout", summary = "Stalled for 10 minutes", durationSeconds = 600.0, openable = true,
          ),
        ),
      ),
      modifier = Modifier.padding(16.dp),
      onOpen = {},
      onStop = {},
    )
  }
}

/** A reply with a diagram and a chart: Markdown around them, each a card that opens full screen. */
@PreviewTest
@Preview(widthDp = 411, heightDp = 420)
@Preview(widthDp = 411, heightDp = 420, uiMode = UI_MODE_NIGHT_YES)
@Composable
fun ReplyArtifacts() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
    io.github.rashkash103.hermes.ui.components.AssistantMessage(
      TranscriptItem.Assistant(
        "a1",
        "Here's the plan:\n\n```mermaid\nflowchart LR\n  A[Seeds] --> B[Plant out]\n```\n\nAnd the harvest:\n\n" +
          "```vega-lite\n{\"title\": \"Tomato harvest\", \"mark\": \"bar\"}\n```\n\nTell me if you want it weekly.",
        streaming = false,
      ),
      modifier = Modifier.padding(16.dp),
    )
  }
}

private val sampleDashboard = """
{"title": "Pipeline pulse", "subtitle": "main · last 7 days", "sections": [
  {"type": "stats", "items": [
    {"label": "Success rate", "value": "91%", "delta": "+3.2 pts", "trend": "up"},
    {"label": "Median run", "value": "6m 12s", "delta": "+48s", "trend": "up", "good": false}]},
  {"type": "callout", "tone": "warning", "title": "Android job is the bottleneck", "text": "It takes 71% of run time."},
  {"type": "chart", "title": "Runs per day", "chart": "stacked", "x": ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"],
   "series": [{"name": "Passed", "tone": "good", "values": [24, 31, 28, 19, 33, 12, 9]},
              {"name": "Failed", "tone": "bad", "values": [3, 2, 5, 1, 2, 0, 1]}]},
  {"type": "table", "title": "Latest runs", "columns": [
    {"key": "c", "label": "Commit", "format": "mono"}, {"key": "s", "label": "Status", "format": "status"},
    {"key": "m", "label": "Minutes", "format": "bar", "max": 12}],
   "rows": [{"c": "2f5ceb0", "s": "Running", "m": 4.2}, {"c": "82495d9", "s": "Passed", "m": 1.3}, {"c": "8d489e6", "s": "Failed", "m": 11.4}]}
]}
""".trimIndent()

/** A dashboard artifact, drawn natively: tiles, a note, a stacked chart and a table. */
@PreviewTest
@Preview(widthDp = 411, heightDp = 1000)
@Preview(widthDp = 411, heightDp = 1000, uiMode = UI_MODE_NIGHT_YES)
@Composable
fun DashboardArtifact() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
    io.github.rashkash103.hermes.ui.artifacts.DashboardView(io.github.rashkash103.hermes.ui.artifacts.Dashboard.parse(sampleDashboard)!!)
  }
}

/** The pinned row above the threads: a dashboard with its headline numbers, and a document. */
@PreviewTest
@Preview(widthDp = 411, heightDp = 260)
@Preview(widthDp = 411, heightDp = 260, uiMode = UI_MODE_NIGHT_YES)
@Composable
fun PinnedArtifacts() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
    val dashboard = io.github.rashkash103.hermes.ui.artifacts.Artifact(io.github.rashkash103.hermes.ui.artifacts.ArtifactKind.Dashboard, sampleDashboard, "Pipeline pulse", 3, "pipeline-pulse")
    val doc = io.github.rashkash103.hermes.ui.artifacts.Artifact(io.github.rashkash103.hermes.ui.artifacts.ArtifactKind.Markdown, "# Garden plan", null, 1, "garden-plan")
    io.github.rashkash103.hermes.ui.threads.PinnedSection(
      listOf(
        io.github.rashkash103.hermes.data.PinnedArtifact(io.github.rashkash103.hermes.data.Pin("t1", "a", "Dashboard", 2), dashboard),
        io.github.rashkash103.hermes.data.PinnedArtifact(io.github.rashkash103.hermes.data.Pin("t2", "b", "Markdown", 1), doc),
      ),
      onRefresh = {},
      onUnpin = {},
      onOpenThread = {},
      modifier = Modifier.padding(16.dp),
    )
  }
}

/** A release tracker: covers with countdowns (placeholders here: previews fetch no pictures) and a calendar. */
@PreviewTest
@Preview(widthDp = 411, heightDp = 900)
@Preview(widthDp = 411, heightDp = 900, uiMode = UI_MODE_NIGHT_YES)
@Composable
fun DashboardReleases() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
    val json = """
      {"title": "Releases", "subtitle": "What's coming out that you follow", "sections": [
        {"type": "gallery", "title": "Coming up", "items": [
          {"title": "Dune: Part Three", "subtitle": "Film", "date": "2026-12-29"},
          {"title": "The Winds of Winter", "subtitle": "Book", "date": "2026-12-21"},
          {"title": "Severance S3", "subtitle": "Show", "date": "2026-12-20"}]},
        {"type": "calendar", "title": "Calendar", "events": [
          {"date": "2026-12-20", "title": "Severance S3", "time": "Show", "tone": "good"},
          {"date": "2026-12-21", "title": "The Winds of Winter", "time": "Book"},
          {"date": "2026-12-29", "title": "Dune: Part Three", "time": "Film"}]}
      ]}
    """.trimIndent()
    io.github.rashkash103.hermes.ui.artifacts.DashboardView(
      io.github.rashkash103.hermes.ui.artifacts.Dashboard.parse(json)!!,
      today = java.time.LocalDate.of(2026, 12, 20),
    )
  }
}

/** A live dashboard: its filters (one changed), its age and a failed refresh; then the filters' sheet. */
@PreviewTest
@Preview(widthDp = 411, heightDp = 900)
@Preview(widthDp = 411, heightDp = 900, uiMode = UI_MODE_NIGHT_YES)
@Composable
fun DashboardLive() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
    fun filter(key: String, label: String, type: String, default: String, options: List<String> = emptyList()) =
      io.github.rashkash103.hermes.data.LiveFilter(
        io.github.rashkash103.hermes.ui.artifacts.Dashboard.Field(key, label, type, options, false, null), default,
      )
    val spec = io.github.rashkash103.hermes.data.LiveSpec(
      300, listOf(filter("city", "City", "select", "Oslo", listOf("Oslo", "Lisbon", "Tokyo")), filter("since", "Since", "date", "")), null,
    )
    val values = mapOf("city" to "Lisbon")
    androidx.compose.foundation.layout.Column {
      io.github.rashkash103.hermes.ui.artifacts.DashboardView(
        io.github.rashkash103.hermes.ui.artifacts.Dashboard.parse(
          """{"title": "City air", "subtitle": "From the monitoring station", "sections": [{"type": "stats", "items": [
            {"label": "City", "value": "Lisbon"}, {"label": "Air quality", "value": "38", "tone": "good", "caption": "index, lower is better"}]}]}""",
        )!!,
        modifier = Modifier.weight(1f),
        header = {
          io.github.rashkash103.hermes.ui.artifacts.LiveControls(
            spec, values, 1_000.0, "Its script took over 20 seconds", java.time.Instant.ofEpochSecond(1_400),
          ) {}
        },
      )
      io.github.rashkash103.hermes.ui.artifacts.FilterFields(spec, values) {}
    }
  }
}

/** A dashboard form, open, and the panel that follows what it sent through each state. */
@PreviewTest
@Preview(widthDp = 411, heightDp = 1000)
@Preview(widthDp = 411, heightDp = 1000, uiMode = UI_MODE_NIGHT_YES)
@Composable
fun DashboardFormAndStatus() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
    val form = io.github.rashkash103.hermes.ui.artifacts.Dashboard.parse(
      """
      {"sections": [{"type": "form", "title": "Track a release", "submit": "Add release", "fields": [
        {"key": "title", "label": "Title", "required": true, "placeholder": "Dune: Part Three"},
        {"key": "kind", "label": "Kind", "options": ["Film", "Show", "Book", "Game", "Album"]},
        {"key": "date", "label": "Release date", "type": "date"},
        {"key": "notes", "label": "Notes", "type": "longtext"}]}]}
      """.trimIndent(),
    )!!.sections.single() as io.github.rashkash103.hermes.ui.artifacts.Dashboard.Form
    androidx.compose.runtime.CompositionLocalProvider(
      io.github.rashkash103.hermes.ui.artifacts.LocalArtifactThread provides io.github.rashkash103.hermes.ui.artifacts.ArtifactThread("s1") {},
    ) {
      androidx.compose.foundation.layout.Column(
        Modifier.padding(16.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
      ) {
        io.github.rashkash103.hermes.ui.artifacts.FormView(form, io.github.rashkash103.hermes.ui.artifacts.FormOrigin("releases", "Releases") {}, startOpen = true)
        listOf(
          io.github.rashkash103.hermes.data.FormStatus.Working(),
          io.github.rashkash103.hermes.data.FormStatus.Working(needsYou = true),
          io.github.rashkash103.hermes.data.FormStatus.Done("Added Mickey 17 to your releases, out March 7."),
          io.github.rashkash103.hermes.data.FormStatus.Failed("slash commands can't be sent from the app."),
        ).forEach { io.github.rashkash103.hermes.ui.artifacts.StatusPanel(it, onOpenThread = {}, onRetry = {}, onDismiss = {}) }
      }
    }
  }
}

/** Picking the dashboard a home-screen widget shows. */
@PreviewTest
@Preview(widthDp = 411, heightDp = 500)
@Preview(widthDp = 411, heightDp = 500, uiMode = UI_MODE_NIGHT_YES)
@Composable
fun DashboardWidgetPicker() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.widget.PickDashboard(
    listOf(
      io.github.rashkash103.hermes.widget.DashboardChoice("releases", "Releases", ""),
      io.github.rashkash103.hermes.widget.DashboardChoice("pipeline", "Pipeline pulse", ""),
    ),
    chosen = "releases",
    onPick = {},
    onClose = {},
  )
}

/** What fills the context window, as its sheet shows it. */
@PreviewTest
@Preview(widthDp = 411, heightDp = 640)
@Preview(widthDp = 411, heightDp = 640, uiMode = UI_MODE_NIGHT_YES)
@Composable
fun ContextBreakdownSheet() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerLow) {
    androidx.compose.foundation.layout.Column(
      androidx.compose.ui.Modifier.padding(16.dp),
      verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
    ) {
      androidx.compose.material3.Text("Context", style = androidx.compose.material3.MaterialTheme.typography.titleLarge)
      io.github.rashkash103.hermes.ui.thread.ContextBreakdownView(
        io.github.rashkash103.hermes.data.ContextBreakdown(
          listOf(
            io.github.rashkash103.hermes.data.ContextBreakdown.Part("conversation", "Conversation", 23400),
            io.github.rashkash103.hermes.data.ContextBreakdown.Part("tool_definitions", "Tool definitions", 12400),
            io.github.rashkash103.hermes.data.ContextBreakdown.Part("skills", "Skills", 4100),
            io.github.rashkash103.hermes.data.ContextBreakdown.Part("system_prompt", "System prompt", 3200),
            io.github.rashkash103.hermes.data.ContextBreakdown.Part("memory", "Memory", 2600),
            io.github.rashkash103.hermes.data.ContextBreakdown.Part("rules", "Rules", 1800),
          ),
          used = 47500,
          max = 128000,
          percent = 37,
          estimated = false,
          model = "deepseek-chat",
          cache = io.github.rashkash103.hermes.data.ContextBreakdown.CacheMisses(
            requests = 31, expected = 1, surprises = 2, recached = 38200, lastCause = "tools_changed", lastExpected = false, subagentSurprises = 0,
          ),
        ),
      )
    }
  }
}

/** Scheduled jobs: one running, one whose last run failed, one paused. */
@PreviewTest
@PhonePreviews
@Composable
fun RoutineTimeline() = RoutineTimelineOf(focus = null)

/** A routine run's notification, opened: the run on a page of its own, over its routine. */
@PreviewTest
@PhonePreviews
@Composable
fun RoutineFromNotification() = HermesTheme(dynamicColor = false) {
  run {
    io.github.rashkash103.hermes.ui.jobs.RunPanelContent(
      name = "Nightly early-meetings heads-up",
      run = io.github.rashkash103.hermes.data.RoutineRun(
        "r4", java.time.Instant.parse("2026-12-19T02:00:00Z"),
        "**Early meetings tomorrow (Fri Dec 19)**\n\n- **08:30** Design review\n- **09:00** Standup\n\nSet an alarm for 07:30.",
      ),
      now = java.time.Instant.parse("2026-12-19T17:00:00Z"), zone = java.time.ZoneId.of("America/New_York"),
      onClose = {}, onOpen = {},
    )
  }
}

@Composable
private fun RoutineTimelineOf(focus: String?) = HermesTheme(dynamicColor = false) {
  val now = java.time.Instant.parse("2026-12-19T17:00:00Z")
  fun run(id: String, at: String, reply: String?) =
    io.github.rashkash103.hermes.data.RoutineRun(id, java.time.Instant.parse(at), reply)
  io.github.rashkash103.hermes.ui.jobs.RoutineScreen(
    name = "Nightly early-meetings heads-up",
    schedule = "every day at 21:00",
    state = io.github.rashkash103.hermes.ui.jobs.RoutineUiState(
      runs = listOf(
        run("r4", "2026-12-19T02:00:00Z", "**Early meetings tomorrow (Fri Dec 19)**\n\n- **08:30** Design review\n- **09:00** Standup\n\nSet an alarm for 07:30."),
        run("r3", "2026-12-18T02:00:00Z", "[SILENT]"),
        run("r2", "2026-12-17T02:00:00Z", "[SILENT]"),
        run("r1", "2026-12-16T02:00:00Z", "**Early meeting tomorrow (Wed Dec 16)**\n\n- **08:00** Vendor call (moved from 10:00)"),
      ),
    ),
    onBack = {}, onOpenRun = {},
    now = now, zone = java.time.ZoneId.of("America/New_York"),
    focus = focus,
  )
}

/** Routines: the morning brief's instruction runs past three lines; one-offs wait, closed, at the end. */
@PreviewTest
@PhonePreviews
@Composable
fun ScheduledJobsList() = ScheduledJobs(oneOffsOpen = false)

/** Routines with the one-offs open and the morning brief's whole instruction shown. */
@PreviewTest
@PhonePreviews
@Composable
fun ScheduledJobsOneOffs() = ScheduledJobs(oneOffsOpen = true, open = setOf("m1"))

@Composable
private fun ScheduledJobs(oneOffsOpen: Boolean, open: Set<String> = emptySet()) = HermesTheme(dynamicColor = false) {
  val now = java.time.Instant.parse("2026-12-19T17:00:00Z")
  fun job(id: String, name: String, schedule: String, prompt: String, paused: Boolean, next: String?, last: String?, status: String?, error: String? = null, skills: List<String> = emptyList(), once: Boolean = false, state: String? = null) =
    io.github.rashkash103.hermes.data.ScheduledJob(
      id, name, schedule, prompt, skills, paused, state ?: if (paused) "paused" else "scheduled",
      next?.let(java.time.Instant::parse), last?.let(java.time.Instant::parse), status, error, once,
    )
  io.github.rashkash103.hermes.ui.jobs.JobsScreen(
    io.github.rashkash103.hermes.ui.jobs.JobsUiState(
      jobs = listOf(
        job(
          "m1", "Morning brief", "every day at 08:00",
          "Summarize my **calendar**, the weather and anything that needs me today.\n\n" +
            "- Start with what's first\n- Then what to prepare: documents to read, people to reply to, things to bring\n" +
            "- If it's going to rain after 4pm, say so\n\nKeep it under ten lines, and stay silent if there's nothing.",
          false, "2026-12-20T13:00:00Z", "2026-12-19T13:00:00Z", "ok",
        ),
        job("r1", "Release check", "Mon, Thu at 10:00", "Research date changes for my tracked releases.", false, "2026-12-21T15:00:00Z", "2026-12-17T15:00:00Z", "error", "web_search: rate limited", listOf("release-tracker")),
        job("p1", "Weekly review", "Sun at 18:00", "Review the week's threads and suggest what to follow up on.", true, null, null, null),
        job("o1", "Dentist reminder", "once at 2026-12-20 14:00", "Remind me about the dentist at 14:30, and that I need to bring the insurance card.", false, "2026-12-20T19:00:00Z", null, null, once = true),
        job("o2", "Check the parcel", "once in 2h", "Check whether the parcel arrived and tell me.", true, null, "2026-12-19T12:00:00Z", "ok", once = true, state = "completed"),
      ),
    ),
    onBack = null, onRefresh = {}, onPause = { _, _ -> }, onRemove = {},
    now = now, zone = java.time.ZoneId.of("America/New_York"),
    oneOffsOpen = oneOffsOpen, openPrompts = open,
  )
}

/** A message's pictures full screen: the second of three, with the controls showing. */
@PreviewTest
@PhonePreviews
@Composable
fun ImageViewerPages() = HermesTheme(dynamicColor = false) {
  fun picture(top: Long, bottom: Long) = android.graphics.Bitmap.createBitmap(800, 600, android.graphics.Bitmap.Config.ARGB_8888).apply {
    android.graphics.Canvas(this).drawPaint(
      android.graphics.Paint().apply { shader = android.graphics.LinearGradient(0f, 0f, 0f, 600f, top.toInt(), bottom.toInt(), android.graphics.Shader.TileMode.CLAMP) },
    )
  }.asImageBitmap()
  val pages = listOf(picture(0xFF8C9EFF, 0xFF1A237E), picture(0xFFFFCC80, 0xFFBF360C), picture(0xFFA5D6A7, 0xFF1B5E20))
  io.github.rashkash103.hermes.ui.components.ImageViewerContent(3, 1, { "Picture ${it + 1} of 3" }, { pages[it] }, onDismiss = {})
}

/** Watching Hermes' desktop: a window open on it, live, and nothing the phone can click. */
@PreviewTest
@PhonePreviews
@Composable
fun DesktopWatching() = HermesTheme(dynamicColor = false) {
  val screen = android.graphics.Bitmap.createBitmap(960, 600, android.graphics.Bitmap.Config.ARGB_8888).apply {
    val c = android.graphics.Canvas(this)
    val p = android.graphics.Paint()
    fun rect(l: Int, t: Int, r: Int, b: Int, color: Long) = c.drawRect(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat(), p.apply { this.color = color.toInt() })
    rect(0, 0, 960, 600, 0xFF2B4C6F)
    rect(0, 0, 960, 28, 0xFF1D1F24)
    rect(120, 90, 840, 520, 0xFFF4F4F2)
    rect(120, 90, 840, 122, 0xFFD8DBE0)
    rect(150, 150, 560, 170, 0xFF9AA3AD)
    rect(150, 190, 700, 210, 0xFF9AA3AD)
    rect(150, 230, 480, 250, 0xFF9AA3AD)
  }.asImageBitmap()
  io.github.rashkash103.hermes.ui.admin.DesktopScreen(io.github.rashkash103.hermes.ui.admin.previewDesktop(screen), onBack = {})
}

/** Hermes without a desktop set up: what it would need. */
@PreviewTest
@PhonePreviews
@Composable
fun DesktopNotSetUp() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.DesktopScreen(
    io.github.rashkash103.hermes.ui.admin.DesktopUiState(io.github.rashkash103.hermes.data.DesktopStatus(true, false, false, listOf("Xvnc", "xfce4-session"), null, null, false)),
    onBack = {},
  )
}

/** Signing Hermes in to an OAuth MCP server: the browser is open, and the address can be pasted. */
@PreviewTest
@PhonePreviews
@Composable
fun McpSignInWaiting() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface {
    io.github.rashkash103.hermes.ui.admin.SignInForm(
      io.github.rashkash103.hermes.ui.admin.SignInState("calendar", io.github.rashkash103.hermes.ui.admin.SignInState.Phase.Waiting("https://accounts.example/auth", catches = true)),
      onOpen = {}, onRetry = {}, onPaste = { true }, onCancel = {},
    )
  }
}

/** Routines that run on arriving somewhere; location only while the app is open, so a nudge to allow it always. */
@PreviewTest
@PhonePreviews
@Composable
fun RoutinesArrivals() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.jobs.JobsScreen(
    io.github.rashkash103.hermes.ui.jobs.JobsUiState(
      jobs = emptyList(),
      arrivals = listOf(
        io.github.rashkash103.hermes.data.Arrival("arr_1", "Home", 0.0, 0.0, 250, "I'm home. What's left for today, and is anything waiting on me?"),
        io.github.rashkash103.hermes.data.Arrival("arr_2", "Gym", 0.0, 0.0, 100, "Log a workout for today.", enabled = false),
      ),
      canSendArrivals = true,
      arrivalsWhenClosed = false,
    ),
    onBack = null, onRefresh = {}, onPause = { _, _ -> }, onRemove = {},
  )
}

/** A new arrival, its place read from where the phone is. */
@PreviewTest
@PhonePreviews
@Composable
fun ArrivalFormFound() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface {
    io.github.rashkash103.hermes.ui.jobs.ArrivalForm(
      io.github.rashkash103.hermes.ui.jobs.Here.Found(0.0, 0.0, 12), onLocate = {}, onSave = { _, _, _ -> },
      startName = "Home", startPrompt = "I'm home. What's left for today?",
    )
  }
}

@PreviewTest
@PhonePreviews
@Composable
fun ThreadExportOptions() = HermesTheme {
  androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerLow) {
    io.github.rashkash103.hermes.ui.thread.ExportOptions(tools = true, onTools = {}, note = null, onSave = {}, onShare = {})
  }
}

/** The mascot in each of its moods, as the app shows them. */
@PreviewTest
@PhonePreviews
@Composable
fun TurtleMoods() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface {
    androidx.compose.foundation.layout.Column(
      androidx.compose.ui.Modifier.padding(24.dp),
      verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
    ) {
      io.github.rashkash103.hermes.ui.mascot.TurtleMood.entries.forEach { mood ->
        androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
          io.github.rashkash103.hermes.ui.mascot.Turtle(mood, size = 88.dp)
          androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.width(24.dp))
          androidx.compose.material3.Text(mood.name, style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
        }
      }
    }
  }
}

/** Compressing a thread: Hermes' report of the sizes before and after, with the turtle on the flat stack. */
@PreviewTest
@PhonePreviews
@Composable
fun ThreadCompressed() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.thread.ThreadChoreDialog(
    io.github.rashkash103.hermes.ui.thread.ThreadChore.Compressed(
      io.github.rashkash103.hermes.data.Compression("Compressed: 120 → 14 messages", 48_210, 9_870, null, changed = true),
    ),
    onClose = {},
  )
}

/** Starting a thread over, while Hermes is at it: the third shout, just before the kick. */
@PreviewTest
@PhonePreviews
@Composable
fun ThreadStartingOver() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.thread.ThreadChoreDialog(io.github.rashkash103.hermes.ui.thread.ThreadChore.Resetting, onClose = {})
}

/** The two thread chores' scenes, frame by frame: the stomp, then the shouts and the kick. */
@PreviewTest
@PhonePreviews
@Composable
fun TurtleScenesPreview() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface {
    androidx.compose.foundation.layout.FlowRow(
      androidx.compose.ui.Modifier.padding(16.dp),
      horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
      verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
    ) {
      val stomps = listOf(
        io.github.rashkash103.hermes.ui.mascot.Stomp(4, 0),
        io.github.rashkash103.hermes.ui.mascot.Stomp(4, 0, lift = 6),
        io.github.rashkash103.hermes.ui.mascot.Stomp(3, 1, dust = true),
        io.github.rashkash103.hermes.ui.mascot.Stomp(0, 4, happy = true),
      )
      stomps.forEach {
        io.github.rashkash103.hermes.ui.mascot.PixelCanvas(io.github.rashkash103.hermes.ui.mascot.Stomp.W, io.github.rashkash103.hermes.ui.mascot.Stomp.H, it.layers(), size = 80.dp)
      }
      val kick = io.github.rashkash103.hermes.ui.mascot.Kick
      listOf(
        io.github.rashkash103.hermes.ui.mascot.Kick(shouts = 1, pose = io.github.rashkash103.hermes.ui.mascot.Kick.Pose.Shout),
        io.github.rashkash103.hermes.ui.mascot.Kick(shouts = 3, pose = io.github.rashkash103.hermes.ui.mascot.Kick.Pose.Shout, beat = 1),
        io.github.rashkash103.hermes.ui.mascot.Kick(pose = io.github.rashkash103.hermes.ui.mascot.Kick.Pose.Out, shift = 1),
        io.github.rashkash103.hermes.ui.mascot.Kick(page = kick.flight[2], pose = io.github.rashkash103.hermes.ui.mascot.Kick.Pose.High, shift = 2),
        kick.closed(),
      ).forEach {
        io.github.rashkash103.hermes.ui.mascot.PixelCanvas(kick.W, kick.H, it.layers(), size = 110.dp)
      }
    }
  }
}

/** Moments from the mascot's animations, still: a stride, a sprint, a yawn, its dreams. */
@PreviewTest
@PhonePreviews
@Composable
fun TurtleMomentsPreview() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface {
    androidx.compose.foundation.layout.FlowRow(
      androidx.compose.ui.Modifier.padding(16.dp),
      horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
      verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
    ) {
      io.github.rashkash103.hermes.ui.mascot.TurtleMoments.all.forEach { m ->
        androidx.compose.foundation.layout.Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
          io.github.rashkash103.hermes.ui.mascot.TurtleCanvas(m.sprite, m.lift, m.shift, m.extras, size = 110.dp)
          androidx.compose.material3.Text(m.name, style = androidx.compose.material3.MaterialTheme.typography.labelMedium)
        }
      }
    }
  }
}

private fun sampleTracker(status: String, note: String? = null, ref: String = "0123456789abcdef") = io.github.rashkash103.hermes.data.Tracker.parse(
  io.github.rashkash103.hermes.core.rpc.GatewayJson.parseToJsonElement(
    """{"ref":"$ref","session_id":"s1","title":"Ship the fix","status":"$status","version":3,"hidden":false,
    "note":${note?.let { "\"$it\"" } ?: "null"},"percent":null,
    "steps":[{"label":"Read the code","state":"done"},{"label":"Make the change","state":"done"},
    {"label":"Run the tests","state":"active"},{"label":"Update the docs","state":"skipped"},{"label":"Open the pull request","state":"pending"}]}""",
  ) as kotlinx.serialization.json.JsonObject,
)!!

/** A tracker over the composer while Hermes works through its steps. */
@PreviewTest
@PhonePreviews
@Composable
fun ThreadProgressDock() = HermesTheme(dynamicColor = false) {
  ThreadScreen(
    ThreadUiState(SampleThreads.finished, ConnectionState.Connected), onSend = {}, onStop = {}, onAnswer = { _, _, _ -> }, onNewThread = {}, onDismissError = {}, onUnpair = {}, onBack = {},
    progress = io.github.rashkash103.hermes.ui.thread.ProgressDockState(sampleTracker("running"), pinned = true),
  )
}

/** Waiting on the user: amber, with Hermes' question. */
@PreviewTest
@PhonePreviews
@Composable
fun ThreadProgressWaiting() = HermesTheme(dynamicColor = false) {
  ThreadScreen(
    ThreadUiState(SampleThreads.finished, ConnectionState.Connected), onSend = {}, onStop = {}, onAnswer = { _, _, _ -> }, onNewThread = {}, onDismissError = {}, onUnpair = {}, onBack = {},
    progress = io.github.rashkash103.hermes.ui.thread.ProgressDockState(sampleTracker("waiting", "Which branch should it go to?"), pinned = false),
  )
}

/** The steps, opened from the dock; with the conclusion card and a pinned card beneath for comparison. */
@PreviewTest
@PhonePreviews
@Composable
fun ProgressPieces() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface {
    androidx.compose.foundation.layout.Column(
      androidx.compose.ui.Modifier.padding(vertical = 16.dp),
      verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
    ) {
      io.github.rashkash103.hermes.ui.progress.ProgressDetail(sampleTracker("waiting", "Which branch should it go to?"), pinned = false, onPin = {}, onHide = {})
      androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(horizontal = 16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
        io.github.rashkash103.hermes.ui.progress.TrackerCard(sampleTracker("running"), onClick = {})
        io.github.rashkash103.hermes.ui.progress.ProgressConclusionCard(
          io.github.rashkash103.hermes.data.ProgressConclusion("ship-the-fix", "Ship the fix", io.github.rashkash103.hermes.data.Tracker.Status.Done, 4, 4, "Merged and deployed"),
        )
      }
    }
  }
}

/** The thread list with a tracker waiting under "Needs you" and one pinned. */
@PreviewTest
@PhonePreviews
@Composable
fun ThreadListProgress() = Threads(
  ThreadListUiState(
    sampleMain, sampleThreads, loading = false, connection = ConnectionState.Connected,
    trackers = listOf(sampleTracker("running", ref = "fedcba9876543210")),
    waitingTrackers = listOf(sampleTracker("waiting", "Which branch should it go to?")),
  ),
)


// ---------- Hermes admin screens ----------

private val sampleUsage = io.github.rashkash103.hermes.data.HermesUsage(
  days = 30,
  totals = io.github.rashkash103.hermes.data.HermesUsage.Totals(47_000.0, 26_000.0, 2_500_000.0, 3_600.0, 4.55, 41, 151),
  daily = listOf(0.12, 0.3, 0.05, 0.0, 0.18, 0.42, 0.19, 0.05, 0.05, 1.0).mapIndexed { i, c ->
    io.github.rashkash103.hermes.data.HermesUsage.Day(java.time.LocalDate.parse("2026-12-11").plusDays(i.toLong()), c, 50_000.0, 2, 8)
  },
  models = listOf(io.github.rashkash103.hermes.data.HermesUsage.Model("claude-opus-5-5", 4.83, 76_000.0, 40, 165)),
  tasks = listOf(
    io.github.rashkash103.hermes.data.HermesUsage.Task("background_review", 0.19, 6, listOf("claude-opus-5-5")),
    io.github.rashkash103.hermes.data.HermesUsage.Task("prompt_suggestion", 0.06, 4, listOf("claude-opus-5-5")),
  ),
  skills = listOf("release-tracker" to 1, "propose-config-change" to 1),
  tools = listOf("terminal" to 92, "web_search" to 33, "read_file" to 4),
)

@PreviewTest
@Preview(name = "light", device = "spec:width=411dp,height=2000dp")
@Preview(name = "dark", device = "spec:width=411dp,height=2000dp", uiMode = UI_MODE_NIGHT_YES)
@Composable
fun AdminUsage() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.UsageScreen(
    io.github.rashkash103.hermes.ui.admin.Loadable.Ready(sampleUsage), 30, {}, {}, today = java.time.LocalDate.parse("2026-12-20"),
    zone = java.time.ZoneOffset.UTC,
  )
}

/** Usage's conversation sections: counts, when (in UTC here), where, notable threads. */
@PreviewTest
@Preview(name = "light", device = "spec:width=411dp,height=2400dp")
@Preview(name = "dark", device = "spec:width=411dp,height=2400dp", uiMode = UI_MODE_NIGHT_YES)
@Composable
fun AdminUsageInsights() = HermesTheme(dynamicColor = false) {
  val today = java.time.LocalDate.parse("2026-12-20")
  // Threads over the last two weeks, mostly mornings and evenings, more on weekdays.
  val starts = (0 until 14).flatMap { d ->
    val day = today.minusDays(d.toLong())
    val hours = if (day.dayOfWeek.value >= 6) listOf(11) else listOf(8, 13, 21).take(1 + d % 3)
    hours.map { h -> day.atTime(h, 15).toEpochSecond(java.time.ZoneOffset.UTC).toDouble() }
  }.filter { (java.time.LocalDate.ofEpochDay((it / 86400).toLong()).dayOfMonth) != 15 }
  val usage = sampleUsage.copy(
    insights = io.github.rashkash103.hermes.data.HermesUsage.Insights(
      threads = starts.size, messages = 412, yours = 198, hermes = 214, toolCalls = 389, hours = 31.5, avgMinutes = 54.0,
      avgMessages = 14.2, unknownCost = 3, unpriced = listOf("deepseek-chat"),
      platforms = listOf(
        io.github.rashkash103.hermes.data.HermesUsage.Platform("gui", 21, 300, 1.0e6, 250),
        io.github.rashkash103.hermes.data.HermesUsage.Platform("matrix", 6, 90, 2.0e5, 100),
        io.github.rashkash103.hermes.data.HermesUsage.Platform("cron", 2, 22, 5.0e4, 39),
      ),
      notable = listOf(
        io.github.rashkash103.hermes.data.HermesUsage.Notable("Longest session", "3h 12m", "Dec 14"),
        io.github.rashkash103.hermes.data.HermesUsage.Notable("Most tool calls", "88 calls", "Dec 18"),
      ),
      starts = starts,
    ),
  ).copy(days = 14)
  androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surface) {
    io.github.rashkash103.hermes.ui.artifacts.DashboardView(
      io.github.rashkash103.hermes.ui.artifacts.Dashboard("Usage", null, usage.insightSections(usage.insights!!, today, java.time.ZoneOffset.UTC)),
      today = today,
    )
  }
}

private val sampleLearning = io.github.rashkash103.hermes.data.Learning(
  nodes = listOf(
    io.github.rashkash103.hermes.data.Learning.Node("release-tracker", "release-tracker", false, "productivity", 14, "agent", false),
    io.github.rashkash103.hermes.data.Learning.Node("google-workspace", "google-workspace", false, "productivity", 6, "agent", true),
    io.github.rashkash103.hermes.data.Learning.Node("commute", "commute", false, "travel", 2, "agent", false),
    io.github.rashkash103.hermes.data.Learning.Node("propose-config-change", "propose-config-change", false, "devops", 3, "agent", false),
    io.github.rashkash103.hermes.data.Learning.Node("m1", "Prefers short, concise answers", true, "memory", 0, "user", false),
    io.github.rashkash103.hermes.data.Learning.Node("m2", "Video games: always PC (Steam)", true, "memory", 0, "memory", false),
    io.github.rashkash103.hermes.data.Learning.Node("m3", "Calendar events: never add attendees", true, "memory", 0, "memory", false),
  ),
  edges = listOf("release-tracker" to "m2", "google-workspace" to "m3", "release-tracker" to "google-workspace"),
)

@PreviewTest
@Preview(name = "light", device = "spec:width=411dp,height=1900dp")
@Preview(name = "dark", device = "spec:width=411dp,height=1900dp", uiMode = UI_MODE_NIGHT_YES)
@Composable
fun AdminLearning() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.LearningScreen(
    io.github.rashkash103.hermes.ui.admin.Loadable.Ready(
      io.github.rashkash103.hermes.ui.admin.LearningState(
        sampleLearning,
        io.github.rashkash103.hermes.data.MemoryStatus(2048, 1024, "", io.github.rashkash103.hermes.data.MemoryStatus.Curator(true, false, 168, "2026-12-17T18:56:00", 3)),
      ),
    ),
    {}, {}, {}, {},
  )
}

@PreviewTest
@PhonePreviews
@Composable
fun AdminSoul() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.SoulScreen(io.github.rashkash103.hermes.ui.admin.Loadable.Ready(sampleSoul), {})
}

private val sampleSoul = io.github.rashkash103.hermes.data.Soul(
  "You are Hermes Agent. Be direct: match the length of your reply to the weight of the ask. No filler, no restating the request back. " +
    "Plain claims over adjectives; when unsure, say so plainly.",
  "9f2c",
  truncated = false,
)

@PreviewTest
@PhonePreviews
@Composable
fun AdminSoulEditing() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.SoulScreen(io.github.rashkash103.hermes.ui.admin.Loadable.Ready(sampleSoul), {}, startEditing = true)
}

@PreviewTest
@PhonePreviews
@Composable
fun AdminExtensions() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.ExtensionsScreen(
    io.github.rashkash103.hermes.ui.admin.Loadable.Ready(
      io.github.rashkash103.hermes.ui.admin.ExtensionsState(
        plugins = listOf(
          io.github.rashkash103.hermes.data.InstalledPlugin("hermes-android", "0.1.0", "Tells the Hermes Android bridge which prompts are open and which turns ended.", "user", true, "enabled"),
          io.github.rashkash103.hermes.data.InstalledPlugin("email-platform", "1.0.0", "Email gateway adapter: polls an IMAP mailbox and replies over SMTP.", "bundled", true, "enabled"),
          io.github.rashkash103.hermes.data.InstalledPlugin("disk-cleanup", "2.0.0", "Auto-track and clean up ephemeral files created during sessions.", "bundled", false, "disabled"),
        ),
        servers = listOf(io.github.rashkash103.hermes.data.McpServer("github", "http", "https://api.githubcopilot.com/mcp/", true, "connected", 41, false)),
      ),
    ),
    {},
  )
}

@PreviewTest
@PhonePreviews
@Composable
fun AdminExtensionsProposed() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.ExtensionsScreen(
    io.github.rashkash103.hermes.ui.admin.Loadable.Ready(
      io.github.rashkash103.hermes.ui.admin.ExtensionsState(
        plugins = listOf(io.github.rashkash103.hermes.data.InstalledPlugin("hermes-android", "0.1.0", "Tells the Hermes Android bridge which prompts are open and which turns ended.", "user", true, "enabled")),
        servers = emptyList(),
        installer = io.github.rashkash103.hermes.data.InstallerInfo("plugin:config-repo", mcpToggle = true),
      ),
    ),
    {},
  )
}

@PreviewTest
@PhonePreviews
@Composable
fun AdminActivity() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.ActivityScreen(
    io.github.rashkash103.hermes.ui.admin.Loadable.Ready(
      listOf(
        io.github.rashkash103.hermes.data.AuditEntry("2026-12-20T12:42:00", "Pixel Fold", true, "hermes.install.mcp.add", "proposed: Opened PR #18: Add the MCP server weather. It applies once you merge it.\nplugin:hermes-android https://weather.example/mcp (with a key)"),
        io.github.rashkash103.hermes.data.AuditEntry("2026-12-20T11:05:00", "Pixel Fold", true, "hermes.soul", "done"),
        io.github.rashkash103.hermes.data.AuditEntry("2026-12-20T04:12:00", "Pixel 9", false, "approval.once", "terminal: git push origin main"),
      ),
    ),
    {},
    rules = io.github.rashkash103.hermes.data.ApprovalRules(
      "manual",
      listOf(
        io.github.rashkash103.hermes.data.ApprovalRules.Rule("send_message(target=telegram:*)", "deny"),
        io.github.rashkash103.hermes.data.ApprovalRules.Rule("mcp_gmail_*", "ask"),
        io.github.rashkash103.hermes.data.ApprovalRules.Rule("read_file", "allow"),
      ),
      null,
    ),
  )
}

@PreviewTest
@PhonePreviews
@Composable
fun AdminPluginCatalog() = HermesTheme(dynamicColor = false) {
  fun entry(name: String, title: String, tier: String, category: String, maintainer: String, version: String, description: String) =
    io.github.rashkash103.hermes.data.CatalogPlugin(
      name, title, "https://github.com/example/$name", "c".repeat(40), description, maintainer, tier, category, version, "", emptyList(), emptyList(),
    )
  io.github.rashkash103.hermes.ui.admin.CatalogScreen(
    io.github.rashkash103.hermes.ui.admin.CatalogState(
      query = "home",
      entries = listOf(
        entry("home-assistant", "Home Assistant", "verified", "automation", "Home folks", "2.1.0", "Lights, locks, thermostats and scenes through your Home Assistant, with confirmations for locks."),
        entry("homebox", "Homebox", "community", "tools", "someone", "0.4.2", "Look up and add items in your Homebox inventory: where things are, warranties, receipts."),
        entry("home-office", "", "community", "general", "desk-tools", "", "Focus timers and a standing reminder for working from home."),
      ),
      total = 3,
      categories = mapOf("automation" to 1, "tools" to 1, "general" to 1),
      loading = false,
    ),
    io.github.rashkash103.hermes.ui.admin.ExtensionsState(
      listOf(io.github.rashkash103.hermes.data.InstalledPlugin("homebox", "0.4.2", "", "user", true, "enabled")),
      emptyList(),
    ),
    {},
  )
}

private val previewCatalogPlugin = io.github.rashkash103.hermes.data.CatalogPlugin(
  "weather-cards", "Weather Cards", "https://github.com/example/weather-cards", "c".repeat(40),
  "Real Open-Meteo forecasts as responsive inline cards: current conditions, hourly forecasts with sunrise and sunset, " +
    "selectable days, common-scale daily temperature bars, local F/C and wind conversion, and 5-to-10/14-day expansion. " +
    "Standard-library Python, explicit fetches only. Forecasts are not guarantees or severe-weather alerts.",
  "kenhendricks00", "community", "tools", "1.0.0", "", emptyList(), emptyList(), readme = true,
)

/** A catalog plugin's page: what it is, proposing it, and its README. */
@PreviewTest
@PhonePreviews
@Composable
fun AdminCatalogPluginPage() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.CatalogPluginPage(
    previewCatalogPlugin, installed = false, canInstall = true, proposes = true, keys = true, working = false, failure = null,
    readme = io.github.rashkash103.hermes.ui.admin.Loadable.Ready(
      io.github.rashkash103.hermes.data.CatalogReadme(
        "# Weather Cards\n\nAsk Hermes for **the forecast** anywhere, and it answers with a card.\n\n## Setup\n\n" +
          "Nothing to set: it uses [Open-Meteo](https://open-meteo.com), which needs no key.\n\n- Current conditions\n- Hourly and daily forecasts\n",
        "https://github.com/example/weather-cards/blob/cccc/README.md", false,
      ),
    ),
    onBack = {}, onInstall = {},
  )
}

/** Proposing it, after biometrics: the button says it's working. */
@PreviewTest
@PhonePreviews
@Composable
fun AdminCatalogPluginProposing() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.CatalogPluginPage(
    previewCatalogPlugin, installed = false, canInstall = true, proposes = true, keys = true, working = true, failure = null,
    readme = io.github.rashkash103.hermes.ui.admin.Loadable.Loading, onBack = {}, onInstall = {},
  )
}

/** How it went: proposed, with the proposal to review. */
@PreviewTest
@PhonePreviews
@Composable
fun AdminCatalogProposed() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.CatalogDonePage(
    previewCatalogPlugin,
    io.github.rashkash103.hermes.ui.admin.CatalogInstall.Done(
      "weather-cards", "Opened PR #22: Install the plugin weather-cards. It applies once you merge it.", "https://git.example/config/pull/22", true,
    ),
    onBack = {},
  )
}

@PreviewTest
@PhonePreviews
@Composable
fun AdminAddExtension() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface {
    io.github.rashkash103.hermes.ui.admin.AddForm(proposes = true, busy = false, keys = true) {}
  }
}

/** An installed plugin's keys: one set, one not, and one only Hermes' side can set. */
@PreviewTest
@PhonePreviews
@Composable
fun AdminPluginKeys() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface {
    io.github.rashkash103.hermes.ui.admin.KeysForm(
      "notes-sync",
      io.github.rashkash103.hermes.ui.admin.Loadable.Ready(
        listOf(
          io.github.rashkash103.hermes.data.PluginKey("NOTES_SYNC_TOKEN", "From your notes app's settings", "https://notes.example/tokens", required = true, set = true, refused = null),
          io.github.rashkash103.hermes.data.PluginKey("NOTES_SYNC_FOLDER", "", "", required = false, set = false, refused = null),
          io.github.rashkash103.hermes.data.PluginKey("OPENAI_API_KEY", "", "", required = false, set = false, refused = "OPENAI_API_KEY is one Hermes reads itself; set it on Hermes' side."),
        ),
      ),
      proposes = true, busy = false,
    ) {}
  }
}

@PreviewTest
@PhonePreviews
@Composable
fun AdminFailed() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.SoulScreen(io.github.rashkash103.hermes.ui.admin.Loadable.Failed("Hermes' soul can't be read right now"), {})
}

/** Hermes' directives in a reply: follow-up chips, a chart, a workflow run and a file on the host. */
@PreviewTest
@PhonePreviews
@Composable
fun ReplyDirectives() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface {
    androidx.compose.foundation.layout.Column(
      androidx.compose.ui.Modifier.padding(16.dp),
    ) {
      io.github.rashkash103.hermes.ui.components.AssistantMessage(
        io.github.rashkash103.hermes.data.TranscriptItem.Assistant(
          key = "a",
          text = """
            Rain moves in by Thursday, so I'd do the long ride tomorrow.

            ::echarts{title="Chance of rain" labels="Mon,Tue,Wed,Thu,Fri" series="Rain %:bar:5,10,20,80,60;High °C:line:24,25,23,19,20" height="320"}

            ::cloud-file{path="/opt/data/workspace/rides/route.gpx"}
            ::workflow{id="ride-plan-42"}

            ::followups{title="What next?" q1="Plan the ride for tomorrow" d1="Route, water stops and timing" q2="Show the hourly forecast" q3="Cancel Thursday's booking" label="1:best:Best; 3:risk" other="true"}
          """.trimIndent(),
          streaming = false,
        ),
        directives = io.github.rashkash103.hermes.ui.components.DirectiveContext(onSend = {}),
      )
    }
  }
}

/** A page in the preview pane asking for the internet. */
@PreviewTest
@Preview(widthDp = 411)
@Preview(widthDp = 411, uiMode = UI_MODE_NIGHT_YES)
@Preview(widthDp = 411, fontScale = 2f)
@Composable
fun PreviewPaneSites() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface {
    androidx.compose.foundation.layout.Column {
      io.github.rashkash103.hermes.ui.artifacts.SiteRequest(listOf("api.weather.gov", "radar.weather.gov"), more = false, onKeep = {}, onAllow = {})
      io.github.rashkash103.hermes.ui.artifacts.SiteRequest(listOf("a-rather-long-name-for-a-content-network.cdn.example.com"), more = true, onKeep = {}, onAllow = {})
    }
  }
}

private val callActions = io.github.rashkash103.hermes.ui.call.CallActions({}, {}, {}, {}, {})

/** A chained call, listening, with what was said so far. */
@PreviewTest
@PhonePreviews
@Composable
fun CallListening() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.call.CallScreen(
    io.github.rashkash103.hermes.voice.CallState(
      sessionId = "s1",
      live = false,
      phase = io.github.rashkash103.hermes.voice.CallPhase.Hearing,
      canGoLive = true,
      level = 0.55f,
    ).said(true, "What should I plant in March?").said(false, "Peas, spinach and onions do well in March.")
      .said(true, "And when do the tomatoes go in?"),
    "Plan the garden",
    callActions,
    still = 1.3f,
  )
}

/** A GPT-Live call while Hermes works, waiting on an approval the user gives on the screen. */
@PreviewTest
@PhonePreviews
@Composable
fun CallWaitingOnApproval() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.call.CallScreen(
    io.github.rashkash103.hermes.voice.CallState(
      sessionId = "s1",
      live = true,
      phase = io.github.rashkash103.hermes.voice.CallPhase.Thinking,
      approval = true,
      activity = "Running the tests",
      muted = true,
      asked = "Run the project's tests and fix whatever fails.",
      thinking = "Two tests fail in the parser. The fixture lost its trailing newline when it was regenerated, " +
        "so the tokenizer stops one line early. Restoring the newline should fix both; I'll run the suite again to be sure.",
    ).said(true, "Run the tests and fix whatever fails."),
    "Ship the fix",
    callActions,
    still = 0.6f,
  )
}

/** Hermes answering: the ring follows its voice, in its own colour. */
@PreviewTest
@PhonePreviews
@Composable
fun CallSpeaking() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.call.CallScreen(
    io.github.rashkash103.hermes.voice.CallState(
      sessionId = "s1",
      live = true,
      phase = io.github.rashkash103.hermes.voice.CallPhase.Speaking,
      level = 0.85f,
    ).said(true, "What should I plant in March?").said(false, "Peas, spinach and onions do well in March."),
    "Plan the garden",
    callActions,
    still = 2.1f,
  )
}

/** Developer options, and the turtle gallery in them. */
@PreviewTest
@PhonePreviews
@Composable
fun DeveloperOptions() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.settings.DeveloperScreen(onBack = {}, onTurtles = {}, onTurnOff = {})
}

@PreviewTest
@PhonePreviews
@Composable
fun TurtleGallery() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.settings.TurtleGalleryScreen(onBack = {})
}

private val apiKeys = io.github.rashkash103.hermes.ui.admin.ApiKeysState(
  listOf(
    io.github.rashkash103.hermes.data.HermesKey("VOICE_TOOLS_OPENAI_KEY", "voice", true, "f3ab-f2a6"),
    io.github.rashkash103.hermes.data.HermesKey("ELEVENLABS_API_KEY", "voice", false, null),
    io.github.rashkash103.hermes.data.HermesKey("GEMINI_LIVE_API_KEY", "voice", false, null),
    io.github.rashkash103.hermes.data.HermesKey("OPENAI_API_KEY", "models", false, null),
    io.github.rashkash103.hermes.data.HermesKey("XAI_API_KEY", "models", true, "0b1c-9e44"),
    io.github.rashkash103.hermes.data.HermesKey("TAVILY_API_KEY", "tools", false, null),
  ),
  io.github.rashkash103.hermes.data.InstallerInfo("plugin:config-repo", keys = true),
)

/** Providers' keys Hermes uses, proposed for review through a config repository. */
@PreviewTest
@PhonePreviews
@Composable
fun ApiKeys() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.ApiKeysScreen(io.github.rashkash103.hermes.ui.admin.Loadable.Ready(apiKeys), {}, {}, false, { _, _ -> })
}

/** Typing a key: its fingerprint shows, to match the one the review shows. */
@PreviewTest
@PhonePreviews
@Composable
fun ApiKeyTyped() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface {
    io.github.rashkash103.hermes.ui.admin.ApiKeyForm(apiKeys.keys[0], proposes = true, busy = false, onSave = {}, initialValue = "sk-test", autoFocus = false)
  }
}

private val endpoints = io.github.rashkash103.hermes.ui.admin.EndpointsState(
  listOf(
    io.github.rashkash103.hermes.data.ModelEndpoint("app-home-box", "home-box", "Home box", "https://llm.home.example/v1", "chat_completions", listOf("qwen3-32b", "llama-4-scout"), 32768, false, null, true),
    io.github.rashkash103.hermes.data.ModelEndpoint("app-together", "together", "Together", "https://api.together.xyz/v1", "", emptyList(), 0, true, "0b1c-9e44", true),
    io.github.rashkash103.hermes.data.ModelEndpoint("my-proxy", "my-proxy", "My proxy", "https://llm.example.com/v1", "", listOf("proxy-large"), 0, true, null, false),
  ),
  io.github.rashkash103.hermes.data.InstallerInfo("plugin:config-repo", keys = true, endpoints = true),
)

/** Model endpoints: the phone's own to change, and one set up on Hermes' side. */
@PreviewTest
@PhonePreviews
@Composable
fun ModelEndpoints() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.ModelEndpointsScreen(io.github.rashkash103.hermes.ui.admin.Loadable.Ready(endpoints), {}, {}, false, { _, _ -> })
}

/** Adding an endpoint: its address, how it speaks, models, and a key with its fingerprint. */
@PreviewTest
@PhonePreviews
@Composable
fun ModelEndpointForm() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface {
    io.github.rashkash103.hermes.ui.admin.EndpointForm(
      editing = null, proposes = true, canKey = true, busy = false, onSave = {},
      initial = io.github.rashkash103.hermes.data.EndpointDraft(
        name = "proxy", url = "https://llm.example.com/v1", apiMode = "chat_completions", models = "llama-4-70b, qwen3-32b", key = "sk-test",
        priceIn = "0.6", priceOut = "1.2",
      ),
    )
  }
}

/** Changing an endpoint that has a key: the key stays unless replaced or removed. */
@PreviewTest
@PhonePreviews
@Composable
fun ModelEndpointEdit() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface {
    io.github.rashkash103.hermes.ui.admin.EndpointForm(editing = endpoints.endpoints[1], proposes = false, canKey = true, busy = false, onSave = {})
  }
}

/** Unpairing, first: what it does. */
@PreviewTest
@PhonePreviews
@Composable
fun UnpairFirstStep() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.settings.UnpairConfirm(onDismiss = {}, onUnpair = {})
}

/** Unpairing, second: the word typed, so Unpair works. */
@PreviewTest
@PhonePreviews
@Composable
fun UnpairSecondStep() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.settings.UnpairConfirm(onDismiss = {}, onUnpair = {}, initialStep = 2, initialTyped = "unpair")
}

private fun voicePreviewState(): io.github.rashkash103.hermes.ui.admin.VoiceState {
  fun s(key: String, group: String, label: String, value: String, default: String, choices: List<String> = emptyList(), suggest: List<String> = emptyList(), whenProvider: String? = null, language: Boolean = false, more: String? = null) =
    io.github.rashkash103.hermes.data.VoiceSetting(key, group, label, value, default, choices, suggest, whenProvider, language, more)
  fun k(name: String, set: Boolean) = io.github.rashkash103.hermes.data.HermesKey(name, "voice", set, if (set) "f3ab-f2a6" else null)
  return io.github.rashkash103.hermes.ui.admin.VoiceState(
    listOf(
      s("voice.voice_chat_mode", "call", "How calls run", "chained", "auto", listOf("auto", "chained", "gpt-live", "grok-live", "gemini-live", "elevenlabs-live")),
      s(
        "voice.gpt_live.voice", "call", "GPT-Live's voice", "", "cedar",
        suggest = listOf("marin", "cedar", "quartz", "ripple", "vesper", "willow", "stone", "gleam", "meridian", "bossa", "tempo", "beacon", "delta", "cinder"),
        more = "https://platform.openai.com/docs/guides/realtime",
      ),
      s("voice.grok_live.voice", "call", "Grok's voice", "", "ara"),
      s("tts.provider", "speak", "Hermes' voice comes from", "edge", "edge", listOf("edge", "openai", "elevenlabs", "gemini", "kittentts")),
      s("tts.openai.voice", "speak", "OpenAI voice", "", "", suggest = listOf("alloy", "nova", "sage"), whenProvider = "openai"),
      s("tts.edge.voice", "speak", "Edge voice", "", "en-US-AriaNeural", whenProvider = "edge"),
      s("stt.provider", "hear", "Hermes hears you with", "local", "local", listOf("local", "groq", "openai")),
      s("stt.language", "hear", "Language you speak", "", "en", language = true),
    ),
    io.github.rashkash103.hermes.data.InstallerInfo(installer = "plugin:hermes-android", keys = true, voiceKeys = true),
    keys = listOf(k("VOICE_TOOLS_OPENAI_KEY", true), k("OPENAI_API_KEY", false), k("XAI_API_KEY", true), k("GROQ_API_KEY", false), k("GEMINI_API_KEY", false), k("ELEVENLABS_API_KEY", false)),
  )
}

/** Voice setup, calls: GPT-Live picked, its voices listed, its key already set so not asked for. */
@PreviewTest
@PhonePreviews
@Composable
fun VoiceSettings() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.VoiceSettingsScreen(
    io.github.rashkash103.hermes.ui.admin.Loadable.Ready(voicePreviewState()),
    onBack = {}, onRefresh = {}, busy = false, onSave = { _, _, _ -> },
    initialEdits = mapOf("voice.voice_chat_mode" to "gpt-live", "voice.gpt_live.voice" to "marin"),
  )
}

/** Voice setup, speaking: OpenAI picked, its voice being played before it's saved. */
@PreviewTest
@PhonePreviews
@Composable
fun VoiceSettingsSample() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.VoiceSettingsScreen(
    io.github.rashkash103.hermes.ui.admin.Loadable.Ready(voicePreviewState()),
    onBack = {}, onRefresh = {}, busy = false, onSave = { _, _, _ -> },
    initialEdits = mapOf("voice.voice_chat_mode" to "gpt-live", "tts.provider" to "openai", "tts.openai.voice" to "nova"),
    initialStep = 2,
    samples = io.github.rashkash103.hermes.ui.admin.VoiceSamples(
      io.github.rashkash103.hermes.ui.admin.SampleState(playing = io.github.rashkash103.hermes.ui.admin.SampleState.key("openai", "nova")), { _, _ -> }, {},
    ),
  )
}

/** Voice setup, speaking: OpenAI's voice couldn't play, for want of credits, said plainly with its link. */
@PreviewTest
@PhonePreviews
@Composable
fun VoiceSettingsSampleError() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.VoiceSettingsScreen(
    io.github.rashkash103.hermes.ui.admin.Loadable.Ready(voicePreviewState()),
    onBack = {}, onRefresh = {}, busy = false, onSave = { _, _, _ -> },
    initialEdits = mapOf("voice.voice_chat_mode" to "gpt-live", "voice.gpt_live.voice" to "alloy", "tts.provider" to "openai", "tts.openai.voice" to "nova"),
    initialStep = 2,
    samples = io.github.rashkash103.hermes.ui.admin.VoiceSamples(
      io.github.rashkash103.hermes.ui.admin.SampleState(
        error = io.github.rashkash103.hermes.ui.admin.SampleState.key("openai", "nova") to
          "TTS generation failed (openai): Error code: 429 - {'error': {'message': 'You have no credits remaining. Add credits to continue using the API at " +
          "https://platform.openai.com/settings/organization/billing/.', 'type': 'insufficient_quota', 'param': None, 'code': 'credit_balance_exhausted'}}",
      ),
      { _, _ -> }, {},
    ),
  )
}

/** Voice setup, the end: proposed for review, with the pull request a tap away. */
@PreviewTest
@PhonePreviews
@Composable
fun VoiceSettingsProposed() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.VoiceSettingsScreen(
    io.github.rashkash103.hermes.ui.admin.Loadable.Ready(voicePreviewState()),
    onBack = {}, onRefresh = {}, busy = false, onSave = { _, _, _ -> },
    initialDone = io.github.rashkash103.hermes.ui.admin.VoiceDone(proposed = true, keys = true, urls = listOf("https://github.com/example/hermes-config/pull/26")),
  )
}

/** Voice setup, calls: GPT-Live's voice, heard through OpenAI's speech before a call. */
@PreviewTest
@Preview(name = "light", device = "spec:width=411dp,height=1300dp")
@Composable
fun VoiceSettingsCallSample() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.VoiceSettingsScreen(
    io.github.rashkash103.hermes.ui.admin.Loadable.Ready(voicePreviewState()),
    onBack = {}, onRefresh = {}, busy = false, onSave = { _, _, _ -> },
    initialEdits = mapOf("voice.voice_chat_mode" to "gpt-live", "voice.gpt_live.voice" to "alloy"),
    samples = io.github.rashkash103.hermes.ui.admin.VoiceSamples(io.github.rashkash103.hermes.ui.admin.SampleState(), { _, _ -> }, {}),
  )
}

/** A newer app on GitHub, and a bridge older than this app, over the thread list. */
@PreviewTest
@PhonePreviews
@Composable
fun UpdateBanners() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface {
    androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp)) {
      io.github.rashkash103.hermes.ui.components.UpdateBanners(previewUpdates(), {}, {}, {}, {})
      io.github.rashkash103.hermes.ui.components.UpdateBanners(
        previewUpdates().copy(download = io.github.rashkash103.hermes.update.UpdateDownload.Running(0.42f), showBehind = false), {}, {}, {}, {},
      )
      io.github.rashkash103.hermes.ui.components.UpdateBanners(
        previewUpdates().copy(download = io.github.rashkash103.hermes.update.UpdateDownload.Failed("The download doesn't match the release's checksum, so it wasn't installed."), showBehind = false),
        {}, {}, {}, {},
      )
    }
  }
}

/** Hermes working on its desktop: its tool card offers to watch, running and done. */
@PreviewTest
@PhonePreviews
@Composable
fun DesktopToolCards() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface {
    androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(16.dp)) {
      val tool = io.github.rashkash103.hermes.data.TranscriptItem.Tool(
        "t1", "computer_use", "screenshot", null, io.github.rashkash103.hermes.data.ToolStatus.Running, null, null,
      )
      io.github.rashkash103.hermes.ui.components.ToolCard(tool, onWatchDesktop = {})
      io.github.rashkash103.hermes.ui.components.ToolCard(
        tool.copy(key = "t2", summary = "click Save", status = io.github.rashkash103.hermes.data.ToolStatus.Succeeded, durationSeconds = 0.4),
        onWatchDesktop = {},
      )
    }
  }
}

/** Pull request cards under a reply: open with a check running, merged, and one with a failed check. */
@PreviewTest
@PhonePreviews
@Composable
fun PullRequestCards() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface {
    androidx.compose.foundation.layout.Column(
      androidx.compose.ui.Modifier.padding(16.dp),
      verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
    ) {
      val pr = io.github.rashkash103.hermes.data.PullRequest(
        "https://github.com/example/garden/pull/26", "example/garden", 26, "Plant peas and spinach in March, onions in April", "open", "sam",
        42, 3, 2, 1, io.github.rashkash103.hermes.data.PullRequest.Checks(3, 0, 1),
      )
      io.github.rashkash103.hermes.ui.components.PullRequestCard(pr)
      io.github.rashkash103.hermes.ui.components.PullRequestCard(pr.copy(number = 25, title = "Raised beds layout", state = "merged", checks = io.github.rashkash103.hermes.data.PullRequest.Checks(4, 0, 0)))
      io.github.rashkash103.hermes.ui.components.PullRequestCard(pr.copy(number = 27, title = "Water on a timer", state = "draft", comments = 0, checks = io.github.rashkash103.hermes.data.PullRequest.Checks(2, 1, 0)))
    }
  }
}

/** A release's notes, before Update. */
@PreviewTest
@PhonePreviews
@Composable
fun WhatsNew() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerLow) {
    io.github.rashkash103.hermes.ui.components.WhatsNewContent(
      previewUpdates().release!!.copy(
        notes = """
          - **Updates from the app.** Settings looks for new releases and installs them, with your OK.
          - **Hear a voice first.** The voice setup plays each speaking voice before you save it.
          - **A temporary thread from the home screen**, from the launcher icon or the widget.

          The voice samples need the bridge from this release.
        """.trimIndent(),
      ),
      {}, {},
    )
  }
}

private fun previewUpdates() = io.github.rashkash103.hermes.update.UpdateState(
  behind = io.github.rashkash103.hermes.data.BridgeFeatures.behind("v0.1.20", "0.1.22"),
  release = io.github.rashkash103.hermes.data.AppRelease(
    io.github.rashkash103.hermes.data.Release(0, 1, 23), "https://github.com/RashKash103/hermes-android/releases/tag/v0.1.23", "",
    io.github.rashkash103.hermes.data.AppRelease.Asset("hermes-0.1.23-foss.apk", "https://github.com/x.apk", 1),
    io.github.rashkash103.hermes.data.AppRelease.Asset("SHA256SUMS", "https://github.com/SHA256SUMS", 1),
  ),
  showBehind = true,
  showRelease = true,
)

/** Voice setup, the review: GPT-Live with its key replaced, Gemini still without one. */
@PreviewTest
@PhonePreviews
@Composable
fun VoiceSettingsReview() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.admin.VoiceSettingsScreen(
    io.github.rashkash103.hermes.ui.admin.Loadable.Ready(voicePreviewState()),
    onBack = {}, onRefresh = {}, busy = false, onSave = { _, _, _ -> },
    initialEdits = mapOf("voice.voice_chat_mode" to "gpt-live", "voice.gpt_live.voice" to "marin", "tts.provider" to "gemini"),
    initialTyped = mapOf("VOICE_TOOLS_OPENAI_KEY" to "sk-test"),
    initialStep = 3,
  )
}

/** Repeat on a loop: hourly, until something happens. */
@PreviewTest
@PhonePreviews
@Composable
fun LoopSheetForm() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerLow) {
    io.github.rashkash103.hermes.ui.thread.LoopForm(
      replacing = true,
      onStart = {},
      initialPrompt = "Check the nightly build and tell me if it broke",
      initialEvery = "1h",
      initialStop = "until",
    )
  }
}

/** Hermes asks to run a command on this phone: what it would run, and Allow once, for the thread, or not. */
@PreviewTest
@PhonePreviews
@Composable
fun DeviceAsking() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerLow) {
    io.github.rashkash103.hermes.ui.device.DeviceAskCard(
      io.github.rashkash103.hermes.data.DeviceAsk(
        "r1", "s1", "terminal", "Run a command: ls -la notes",
        "cd notes\nls -la\ngrep -rn \"TODO\" . | head -20",
      ),
      waiting = 1, onAllow = {}, onDeny = {},
    )
  }
}

/** The setting: off, asking each time, or not asking. */
@PreviewTest
@PhonePreviews
@Composable
fun PhoneDeviceSetting() = HermesTheme(dynamicColor = false) {
  io.github.rashkash103.hermes.ui.device.PhoneDeviceScreen(
    io.github.rashkash103.hermes.data.DeviceMode.Ask,
    io.github.rashkash103.hermes.data.Ability.Setting.entries.associateWith { io.github.rashkash103.hermes.data.DeviceMode.Ask },
    io.github.rashkash103.hermes.ui.device.BackgroundAccess(locationAlways = false, overlay = false),
    {}, { _, _ -> }, onBack = {},
  )
}

private fun toolAsk(ability: io.github.rashkash103.hermes.data.Ability, payload: String) =
  io.github.rashkash103.hermes.data.ToolAsk("r1", "s1", ability, io.github.rashkash103.hermes.core.rpc.GatewayJson.parseToJsonElement(payload) as kotlinx.serialization.json.JsonObject)

/** Hermes asks where the phone is, saying why: Share, after biometrics, or not. */
@PreviewTest
@PhonePreviews
@Composable
fun LocationAsking() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerLow) {
    io.github.rashkash103.hermes.ui.device.ToolAskCard(
      toolAsk(io.github.rashkash103.hermes.data.Ability.Location, """{"why":"To find coffee open now near you"}"""),
      waiting = 0, onAllow = {}, onDeny = {},
    )
  }
}

/** Hermes asks to set an alarm: the time and what for. */
@PreviewTest
@PhonePreviews
@Composable
fun AlarmAsking() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerLow) {
    io.github.rashkash103.hermes.ui.device.ToolAskCard(
      toolAsk(io.github.rashkash103.hermes.data.Ability.Alarm, """{"hour":9,"minute":25,"label":"Design review","why":"Five minutes before your 9:30 meeting"}"""),
      waiting = 1, onAllow = {}, onDeny = {},
    )
  }
}

/** Hermes asks to run one of the Tasker tasks the user allowed, with its inputs. */
@PreviewTest
@PhonePreviews
@Composable
fun TaskerAsking() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerLow) {
    io.github.rashkash103.hermes.ui.device.ToolAskCard(
      toolAsk(io.github.rashkash103.hermes.data.Ability.TaskerRun, """{"task":"Porch light","inputs":{"minutes":"10"},"why":"It's getting dark and you're nearly home"}"""),
      waiting = 0, onAllow = {}, onDeny = {},
    )
  }
}

/** The Tasker tasks Hermes may run, with Tasker still to allow it. */
@PreviewTest
@PhonePreviews
@Composable
fun TaskerTasksSetting() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface {
    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.padding(16.dp)) {
      io.github.rashkash103.hermes.ui.device.TaskerSection(
        io.github.rashkash103.hermes.ui.device.TaskerSettings(
          io.github.rashkash103.hermes.data.TaskerStatus.NoExternalAccess,
          listOf(
            io.github.rashkash103.hermes.data.TaskerTask("Porch light", "Turns the porch light on. Input: minutes"),
            io.github.rashkash103.hermes.data.TaskerTask("Battery", "Answers with the battery level"),
          ),
        ),
        io.github.rashkash103.hermes.ui.device.TaskerActions(),
      )
    }
  }
}

/** Hermes asks to add an event to the calendar. */
@PreviewTest
@PhonePreviews
@Composable
fun CalendarAsking() = HermesTheme(dynamicColor = false) {
  androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerLow) {
    io.github.rashkash103.hermes.ui.device.ToolAskCard(
      toolAsk(io.github.rashkash103.hermes.data.Ability.AddCalendarEvent, """{"title":"Dentist","start":"2026-12-24T09:00","end":"2026-12-24T10:00","location":"12 High St","why":"You asked me to book it in"}"""),
      waiting = 0, onAllow = {}, onDeny = {},
    )
  }
}
