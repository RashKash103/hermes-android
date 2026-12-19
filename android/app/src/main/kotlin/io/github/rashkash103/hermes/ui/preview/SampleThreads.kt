package io.github.rashkash103.hermes.ui.preview

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.data.ChildTranscript
import io.github.rashkash103.hermes.data.ConnectionTarget
import io.github.rashkash103.hermes.data.Goal
import io.github.rashkash103.hermes.data.Heartbeat
import io.github.rashkash103.hermes.data.MoaReference
import io.github.rashkash103.hermes.data.ModelSuggestion
import io.github.rashkash103.hermes.data.NoticeTone
import io.github.rashkash103.hermes.data.ProcessOutput
import io.github.rashkash103.hermes.data.Reaction
import io.github.rashkash103.hermes.data.SessionControl
import io.github.rashkash103.hermes.data.SideKind
import io.github.rashkash103.hermes.data.Subagent
import io.github.rashkash103.hermes.data.Suggestion
import io.github.rashkash103.hermes.data.Todo
import io.github.rashkash103.hermes.data.TodoList
import io.github.rashkash103.hermes.data.ToolLabel
import io.github.rashkash103.hermes.data.ToolProgress
import io.github.rashkash103.hermes.data.ToolStatus
import io.github.rashkash103.hermes.data.Transcript
import io.github.rashkash103.hermes.data.TranscriptItem
import io.github.rashkash103.hermes.data.Usage
import kotlinx.serialization.json.jsonObject

/** Sample threads for previews, UI tests and screenshot tests. */
object SampleThreads {
  /** A delegated child part-way through, as session.transcript {subagent_id} pages it. */
  fun child(running: Boolean): ChildTranscript = ChildTranscript().merge(
    GatewayJson.parseToJsonElement(
      """{"session_id":"s1","subagent_id":"sa_1","next_cursor":"5","reset":false,"available":true,"running":$running,"rows":[
        {"role":"user","text":"Check the changelog against the merged PRs","row_id":1,"row_kind":"message"},
        {"role":"tool","name":"read_file","context":"CHANGELOG.md","args":{"path":"CHANGELOG.md"},"tool_call_id":"c1","row_kind":"message"},
        {"role":"tool","name":"terminal","context":"git log --oneline -20","args":{"command":"git log --oneline -20"},"tool_call_id":"c2","row_kind":"message"},
        {"role":"user","text":"Skip the dependency bumps","row_id":4,"row_kind":"message"},
        {"role":"assistant","text":"Understood: leaving out the dependency bumps. Two PRs are missing from the changelog.","row_id":5,"row_kind":"message"}
      ]}""",
    ).jsonObject,
  )

  val running = Transcript(
    sessionId = "s1",
    title = "Clean up the build cache",
    running = true,
    executionGeneration = 3,
    items = listOf(
      TranscriptItem.User("u1", "Free some disk space on the build box"),
      TranscriptItem.Thinking("t1", "The cache under /var/cache/build is the usual culprit.", streaming = false, durationMillis = 12_000),
      TranscriptItem.Tool(
        "c1", "terminal", "du -sh /var/cache/build", GatewayJson.parseToJsonElement("""{"command":"du -sh /var/cache/build"}""").jsonObject,
        ToolStatus.Succeeded, "18G\t/var/cache/build", 0.41,
      ),
      TranscriptItem.Assistant("a1", "The build cache is **18 GB**. I'll prune entries older than a week.", streaming = false),
      TranscriptItem.Tool("c2", "terminal", "find /var/cache/build -mtime +7 -delete", null, ToolStatus.Running, null, null),
    ),
  )

  /** Mid-thought: the reasoning is still streaming in. */
  val thinking = Transcript(
    sessionId = "s2",
    title = "Plan the garden",
    running = true,
    executionGeneration = 1,
    items = listOf(
      TranscriptItem.User("u1", "What should I plant in March? Beds are 4×8, part shade."),
      TranscriptItem.Thinking(
        "t1",
        "Part shade rules out tomatoes and peppers. Cool-season crops tolerate it: peas, spinach, " +
          "lettuce, chard. In March the soil is still cold, so direct-sow peas and spinach, and start " +
          "lettuce in modules. Three 4×8 beds is 96 sq ft; a square-foot layout gives about sixteen " +
          "pea squares along the north trellis, then spinach and lettuce in front where it's brighter.",
        streaming = true,
      ),
    ),
  )

  val question = running.copy(
    items = running.items.dropLast(1) + TranscriptItem.Question(
      "q1", "q1", 3, "Also clear the Docker image cache?", listOf("Yes", "No"), multiSelect = false, open = true,
    ),
  )

  val approval = running.copy(
    items = running.items.dropLast(1) + TranscriptItem.Approval(
      "p1", "p1", 3, "rm -rf /var/cache/build/*", "Recursive delete", listOf("once", "deny", "session", "always"), open = true,
    ),
  )

  val finished = running.copy(
    running = false,
    items = running.items.dropLast(1) + listOf(
      TranscriptItem.Tool("c2", "terminal", "find /var/cache/build -mtime +7 -delete", null, ToolStatus.Failed, "Permission denied", 1.2),
      TranscriptItem.Assistant("a2", "Pruning failed: the cache is owned by root.", streaming = false),
      TranscriptItem.ScheduledDelivery("d1", "Morning brief", "Rain from 3pm. Two meetings."),
      TranscriptItem.Notice("n1", "The run failed", isError = true),
    ),
  )

  /** Agents at work: a task list, a goal, subagents, a tool with progress and labels. */
  val agents = Transcript(
    sessionId = "s3",
    title = "Release 1.2",
    running = true,
    executionGeneration = 4,
    step = 6,
    thinking = "(⚔) holding the line...",
    todos = TodoList(
      listOf(
        Todo("1", "Bump the version", "completed", null),
        Todo("2", "Run the test suite", "in_progress", null),
        Todo("3", "Write release notes", "pending", null),
      ),
      revision = 3,
    ),
    control = SessionControl(Goal("Ship 1.2 today", "active", 4, 20, emptyList(), null), null, Heartbeat("check CI", "active", 900, 2), "r1"),
    usage = Usage("opus", 80_000, 9_000, 0, 89_000, 12, 89_000, 200_000, 44, 71, 1.37),
    processes = mapOf("p1" to ProcessOutput("p1", "> gradle test\nBUILD SUCCESSFUL", open = true)),
    items = listOf(
      TranscriptItem.User("u1", "Cut the 1.2 release"),
      TranscriptItem.Subagents(
        "sub-d1",
        listOf(
          Subagent("a", null, "Check the changelog against merged PRs", 0, 2, "completed", durationSeconds = 8.2, summary = "All 14 PRs listed."),
          Subagent("b", null, "Run the Android tests", 1, 2, "running", tools = listOf("terminal  ./gradlew test"), openable = true),
          Subagent("b1", "b", "Fix the flaky screenshot test", 0, 1, "queued"),
        ),
      ),
      TranscriptItem.Tool(
        "c1", "github_upload", "Uploading release assets", null, ToolStatus.Running, null, null,
        progress = ToolProgress(3.0, 5.0, null, "app-release.apk"),
        labels = listOf(ToolLabel("app", "GitHub · upload asset", "GitHub", "upload asset", null)),
      ),
    ),
  )

  /** Cards Hermes can send: Mixture of Agents, a plugin card, a side answer, a preview, connections, a failure. */
  val cards = Transcript(
    sessionId = "s4",
    title = "Research",
    items = listOf(
      TranscriptItem.MixtureOfAgents(
        "moa-1",
        listOf(MoaReference("gpt-5", "Use a B-tree."), MoaReference("gemini", "An LSM tree suits writes.")),
        done = 2, total = 2, aggregator = "opus", aggregating = true,
      ),
      TranscriptItem.PluginCard("card-w-1", "wisdom", "1", "**Tip:** you can steer a running turn from the composer.", null, emptyMap()),
      TranscriptItem.SideResult("side-b1", SideKind.Btw, "b1", "What's the date?", "Friday 18 December."),
      TranscriptItem.Preview("preview-1", "https://example.com/report", "Report draft"),
      TranscriptItem.Connection(
        "conn-o1", "o1", 2, null,
        listOf(
          ConnectionTarget("github", "connector", "connect", "pending", null, "Sign in to let Hermes open pull requests.", "https://github.com/login"),
          ConnectionTarget("linear", "connector", "connect", "connected", null, null, null),
        ),
        settled = false, settledBy = null,
      ),
      TranscriptItem.TurnFailure(
        "err-1", "You hit your daily limit.", "usage_limit", retryable = false, resetsAtMillis = null, billingUrl = "https://portal.example/billing",
        suggestions = listOf(ModelSuggestion("mini", "Mini", "other", "free")),
      ),
    ),
  )

  /** A finished turn with reactions, notes of each tone, a diff and a suggested reply. */
  val reactions = Transcript(
    sessionId = "s5",
    title = "Fix the typo",
    turnId = "t1",
    turnComplete = true,
    suggestion = Suggestion("Open a pull request?", "t1"),
    items = listOf(
      TranscriptItem.User("u1", "Fix the typo in the README", rowId = 1, steer = false),
      TranscriptItem.Tool(
        "c1", "patch", "README.md", null, ToolStatus.Succeeded, "applied", 0.2,
        diff = "--- a/README.md\n+++ b/README.md\n@@ -1 +1 @@\n-# Hemres\n+# Hermes",
      ),
      TranscriptItem.Notice("n1", "Switched to fake-model-large", isError = false, tone = NoticeTone.Model),
      TranscriptItem.Notice("n2", "Memory updated", isError = false, tone = NoticeTone.Memory),
      TranscriptItem.Assistant("a1", "Fixed: **Hemres** → **Hermes**.", streaming = false, rowId = 2, reactions = listOf(Reaction("👍", byAgent = false))),
      TranscriptItem.User("u2", "thanks!", rowId = 3, reactions = listOf(Reaction("❤️", byAgent = true))),
      TranscriptItem.Activity("act-t1", listOf("Saved README.md")),
    ),
  )

  /** Two providers; the second model thinks at a chosen level. */
  val models = io.github.rashkash103.hermes.data.ModelOptions(
    current = io.github.rashkash103.hermes.data.ModelRoute("claude-sonnet-5-5", "anthropic"),
    providers = listOf(
      io.github.rashkash103.hermes.data.ProviderModels(
        "anthropic", "Anthropic",
        listOf(
          io.github.rashkash103.hermes.data.ModelChoice("claude-opus-5-5", "anthropic", true, listOf("low", "medium", "high", "xhigh", "max"), "$5.00 in · $25.00 out"),
          io.github.rashkash103.hermes.data.ModelChoice("claude-sonnet-5-5", "anthropic", true, listOf("low", "medium", "high", "xhigh", "max"), "$3.00 in · $15.00 out"),
          io.github.rashkash103.hermes.data.ModelChoice("claude-haiku-5-5", "anthropic", false, emptyList(), "$1.00 in · $5.00 out"),
        ),
      ),
      io.github.rashkash103.hermes.data.ProviderModels(
        "openrouter", "OpenRouter",
        listOf(io.github.rashkash103.hermes.data.ModelChoice("openrouter/qwen/qwen3-coder", "openrouter", price = "Free")),
        warning = "Daily limit resets at 5 PM.",
      ),
    ),
  )
}
