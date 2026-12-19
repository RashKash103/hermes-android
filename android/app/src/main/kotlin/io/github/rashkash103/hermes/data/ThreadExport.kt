package io.github.rashkash103.hermes.data

import java.time.LocalDate

/**
 * A thread as Markdown, to share or save: who said what, in order. Reasoning, notices and live
 * state are left out; tool calls only when [tools] asks for them, as one line each.
 */
object ThreadExport {
  fun markdown(transcript: Transcript, title: String, tools: Boolean = false, today: LocalDate = LocalDate.now()): String = buildString {
    append("# ").append(title.ifBlank { "Hermes thread" }).append("\n\n")
    append("_Exported from Hermes on ").append(today).append("_\n")
    var speaker: String? = null
    fun say(who: String, text: String) {
      if (text.isBlank()) return
      if (who != speaker) append("\n**").append(who).append("**\n\n") else append("\n")
      speaker = who
      append(text.trim()).append("\n")
    }
    for (item in transcript.items) {
      when (item) {
        is TranscriptItem.User -> if (!item.queued) say("You", item.text)
        is TranscriptItem.Assistant -> say("Hermes", item.text)
        is TranscriptItem.ScheduledDelivery -> say("Hermes (${item.jobName})", item.text)
        is TranscriptItem.SideResult -> say(
          if (item.kind == SideKind.Btw) "By the way" + (item.question?.let { ": $it" }.orEmpty()) else "Background task",
          item.text,
        )
        is TranscriptItem.CommandResult -> say("You", "`${item.command}`\n\n```\n${item.output.trimEnd()}\n```")
        is TranscriptItem.Tool -> if (tools) {
          val what = item.summary.lines().firstOrNull()?.takeIf { it.isNotBlank() }?.let { " `${it.take(120)}`" }.orEmpty()
          val how = when (item.status) {
            ToolStatus.Failed -> " (failed)"
            ToolStatus.Running, ToolStatus.Generating -> " (running)"
            else -> ""
          }
          if (speaker != "Hermes") {
            append("\n**Hermes**\n\n")
            speaker = "Hermes"
          } else {
            append("\n")
          }
          append("> Used ").append(item.name).append(what).append(how).append("\n")
        }
        else -> Unit
      }
    }
  }

  /** A file name for the export: the title's words, safe on any file system. */
  fun fileName(title: String): String =
    title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(60).ifEmpty { "hermes-thread" } + ".md"
}
