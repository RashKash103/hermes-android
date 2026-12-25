package io.github.rashkash103.hermes.data

/**
 * What the app does with every event Hermes v1.0.7 can send (docs/spikes/events.md). A unit test
 * checks this against the vendored contract, so a new event in a Hermes update fails the build
 * until someone decides what it means on a phone.
 */
object EventCatalog {
  enum class Where {
    /** Becomes or changes a row in the thread ([TranscriptReducer]). */
    Thread,

    /** Changes the thread's state around the transcript: status, todos, usage, notices ([TranscriptReducer]). */
    ThreadState,

    /** App-wide state or a refresh signal ([GlobalEvents]). */
    App,

    /** Handled by the connection or repository (handshake, server requests). */
    Connection,

    /** Can't reach a phone, or only means something on the desktop; [Handling.why] says which. */
    Ignored,
  }

  data class Handling(val where: Where, val what: String)

  private fun thread(what: String) = Handling(Where.Thread, what)
  private fun state(what: String) = Handling(Where.ThreadState, what)
  private fun app(what: String) = Handling(Where.App, what)
  private fun ignored(why: String) = Handling(Where.Ignored, why)

  val events: Map<String, Handling> = mapOf(
    // The reply.
    "message.start" to state("opens the turn; an automation turn adds a note saying what started it"),
    "message.delta" to thread("streams the reply, deduplicated by turn, segment and offset"),
    "message.interim" to thread("seals a segment; unstreamed commentary becomes its own bubble"),
    "message.complete" to thread("settles the turn: final text, failure card, warnings, usage, row ids"),
    "reasoning.delta" to thread("streams the thinking block"),
    "reasoning.available" to thread("a whole thinking block from a provider that doesn't stream it"),
    "thinking.delta" to state("the provider-wait phrase under the working indicator"),
    // Tools.
    "tool.generating" to thread("a placeholder tool card while the model writes the call"),
    "tool.start" to thread("a running tool card with its inner-call labels"),
    "tool.progress" to thread("a progress bar on the tool card"),
    "tool.complete" to thread("settles the tool card: output, diff, image, todos"),
    "tool.output_risk" to thread("a risk badge on the tool card (legacy route; rarely reaches a phone)"),
    "todo.updated" to state("the task list above the composer"),
    // Agents.
    "subagent.spawn_requested" to thread("adds a child to the subagent tree"),
    "subagent.start" to thread("marks the child running"),
    "subagent.tool" to thread("a tool line under the child"),
    "subagent.progress" to thread("a batched progress line under the child"),
    "subagent.thinking" to thread("the child's reasoning"),
    "subagent.complete" to thread("the child's status, summary, tokens and files"),
    "moa.progress" to thread("Mixture-of-Agents reference progress"),
    "moa.reference" to thread("one reference model's answer"),
    "moa.phase" to thread("names the aggregator"),
    "moa.aggregating" to thread("the aggregator started"),
    "background.complete" to thread("a /background task's answer card"),
    "btw.complete" to thread("a /btw side question's answer card"),
    // Prompts and operations.
    "connection.request" to thread("a connections card with links to sign in, Skip and Continue"),
    "connection.update" to thread("updates the connections card"),
    "request.cancel" to thread("closes a sudo or secret card"),
    "approval.cancelled" to thread("closes approval cards, when it names this session"),
    // Cards, notes and reactions.
    "plugin.card" to thread("a plugin card; a known directive gets a native renderer, else its text"),
    "review.summary" to thread("a memory-updated note"),
    "notice" to thread("an info note (legacy route)"),
    "error" to thread("a failure card (legacy route)"),
    "agent.print" to thread("lines in the turn's activity card"),
    "status.update" to state("status line; compaction indicator; fallbacks get a note, warnings go to activity"),
    "message.reaction" to thread("reaction chips on the bubble, matched by row id or role"),
    "reaction" to state("floating hearts"),
    "preview.open" to thread("a preview card with Open for web links"),
    "preview.close" to thread("marks the preview card closed"),
    "pane.reveal" to state("opens the matching screen: sessions, terminal output, or the latest message"),
    // Session state.
    "session.info" to state("model, title, folder, branch, fences"),
    "session.title" to state("the title (legacy route; the authority sends it in session.info)"),
    "session.usage" to state("token and context meter"),
    "session.control.update" to state("goal, loop and heartbeat chips"),
    "session.reclaimed" to state("resubscribes, when it names this session"),
    "session.resume_progress" to state("a loading line (legacy route)"),
    "prompt.suggestion" to state("a suggested reply above the composer; tapping fills the draft"),
    "notification.show" to state("a keyed banner; same key replaces"),
    "notification.clear" to state("withdraws the banner"),
    "agent.terminal.output" to state("background process output, in the processes sheet"),
    "terminal.close" to state("marks the process closed"),
    // App-wide.
    "gateway.ready" to Handling(Where.Connection, "the handshake; its skin seeds the optional Hermes theme"),
    "skin.changed" to app("the optional Hermes theme"),
    "sessions.changed" to app("reloads the thread list"),
    "projects.changed" to app("reloads the thread list and folders"),
    "model_catalog.changed" to app("reloads the model picker"),
    "provider.auth.changed" to ignored("Hermes 1.1: a provider sign-in went stale or came back; no banner for it yet"),
    "skills.changed" to app("marks the command catalog stale"),
    "cron.changed" to app("marks scheduled jobs stale"),
    "platforms.changed" to app("marks messaging platform status stale"),
    "pairing.changed" to app("marks Hermes pairing state stale"),
    "setup.ready" to app("a banner when Hermes' setup failed"),
    "free_tier.challenge" to app("a banner to finish Nous Portal's browser check"),
    "display.status" to app("shows when Hermes is using its own screen"),
    "display.lease" to app("who controls Hermes' screen"),
    "display.install.log" to ignored("install output for Hermes' screen, from a desktop settings action"),
    "display.install.done" to ignored("only follows an install the desktop started"),
    "groups.changed" to ignored("Group Chat rooms, a desktop plugin feature"),
    "bot_relay.outbox.pending" to ignored("the desktop's bots plugin drains this outbox; a second drainer would duplicate"),
    "onboarding.ended" to ignored("the desktop's first-run onboarding"),
    "billing.step_up.verification" to ignored("sent only to the socket that called billing.step_up, which the app never calls"),
    "browser.progress" to ignored("sent only to the caller of browser.manage"),
    "pet.changed" to ignored("the desktop's pet"),
    "pet.generate.progress" to ignored("sent only to the caller of pet.generate"),
    "pet.hatch.progress" to ignored("sent only to the caller of pet.hatch"),
    "preview.restart.progress" to ignored("sent only to callers of preview.restart, a desktop action"),
    "preview.restart.complete" to ignored("sent only to callers of preview.restart"),
    "tip.show" to ignored("points at an element of the desktop window"),
    "voice.status" to ignored("the Hermes host's own microphone"),
    "voice.partial" to ignored("the Hermes host's own microphone"),
    "voice.transcript" to ignored("the Hermes host's own microphone"),
    "voice.interrupted" to ignored("the Hermes host's own microphone"),
    "wake.detected" to ignored("the Hermes host's own wake word"),
    // On the authority stream but not in the contract (events.md §4).
    "approval.request" to thread("an approval card"),
    "approval.settled" to thread("closes the approval card"),
    "clarify.request" to thread("a question card"),
    "clarify.settled" to thread("closes the question card"),
    "session.replay_gap" to state("resubscribes for a fresh snapshot"),
    "agent.step" to state("the step count under the working indicator"),
    "session.updated" to ignored("a session.mutate result; session.info carries what changed"),
    "session.tools_changed" to thread("a line in the activity card"),
  )

  /** plugin.<id>.<event> session events are kept per plugin for its card renderer. */
  fun handlingOf(type: String): Handling? = events[type]
    ?: if (type.startsWith("plugin.") && type.count { it == '.' } >= 2) state("kept for the plugin's card renderer") else null
}
