package io.github.rashkash103.hermes.ui.preview

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.data.ToolStatus
import io.github.rashkash103.hermes.data.Transcript
import io.github.rashkash103.hermes.data.TranscriptItem
import kotlinx.serialization.json.jsonObject

/** Sample threads for previews, UI tests and screenshot tests. */
object SampleThreads {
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
      "p1", "p1", 3, "rm -rf /var/cache/build/*", "Recursive delete", listOf("once", "deny"), open = true,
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
