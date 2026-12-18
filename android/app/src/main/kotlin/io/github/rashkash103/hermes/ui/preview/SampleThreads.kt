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
      TranscriptItem.Thinking("t1", "The cache under /var/cache/build is the usual culprit.", streaming = false),
      TranscriptItem.Tool(
        "c1", "terminal", "du -sh /var/cache/build", GatewayJson.parseToJsonElement("""{"command":"du -sh /var/cache/build"}""").jsonObject,
        ToolStatus.Succeeded, "18G\t/var/cache/build", 0.41,
      ),
      TranscriptItem.Assistant("a1", "The build cache is **18 GB**. I'll prune entries older than a week.", streaming = false),
      TranscriptItem.Tool("c2", "terminal", "find /var/cache/build -mtime +7 -delete", null, ToolStatus.Running, null, null),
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
}
