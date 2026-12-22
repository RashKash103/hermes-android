package io.github.rashkash103.hermes.data

/**
 * A loop built on the phone, as the /loop command Hermes parses (hermes_cli/loops.py
 * parse_loop_args): `/loop [interval] <prompt> [--times N] [--until ...] [--forever] [--later]`.
 * --until runs to the end of the line, so it goes last.
 */
data class LoopCommand(
  val prompt: String,
  /** An interval Hermes reads (5m, 1h, 1d), or null for Hermes to pace itself. */
  val every: String? = null,
  val stop: Stop = Stop.Default,
  /** The first run waits one interval rather than starting now. */
  val later: Boolean = false,
) {
  sealed interface Stop {
    /** Hermes' own cap (loops.max_ticks, 100 unless set). */
    data object Default : Stop
    data class Times(val n: Int) : Stop
    data class Until(val condition: String) : Stop
    /** No cap at all. */
    data object Never : Stop
  }

  /** Why Hermes couldn't run it as meant, or null when it can. */
  val problem: String?
    get() {
      val p = prompt.trim()
      return when {
        p.isEmpty() -> "Say what Hermes should do each time."
        p.startsWith("/") -> "A loop runs a message, not a command."
        FLAG.containsMatchIn(" $p") -> "Leave out --times, --until, --forever and --later: pick them below."
        every != null && !INTERVAL.matches(every) -> "Pick how often."
        stop is Stop.Times && stop.n !in 1..MAX_TIMES -> "From 1 to $MAX_TIMES times."
        stop is Stop.Until && stop.condition.isBlank() -> "Say when it should stop."
        stop is Stop.Until && FLAG.containsMatchIn(" ${stop.condition}") -> "Leave out --times, --until, --forever and --later."
        // A first word Hermes would read as an interval would change how often it runs.
        every == null && INTERVAL.matches(p.substringBefore(' ').substringBefore('\n')) -> "Start with something other than a time, or pick how often below."
        p.substringBefore(' ').equals("every", ignoreCase = true) -> "Start with something other than \"every\", or pick how often below."
        else -> null
      }
    }

  /** The command, or null when [problem] says why not. */
  val text: String?
    get() {
      if (problem != null) return null
      return buildString {
        append("/loop")
        every?.let { append(' ').append(it) }
        append(' ').append(prompt.trim())
        if (later) append(" --later")
        when (stop) {
          Stop.Default -> Unit
          Stop.Never -> append(" --forever")
          is Stop.Times -> append(" --times ").append(stop.n)
          is Stop.Until -> append(" --until ").append(stop.condition.trim())
        }
      }
    }

  companion object {
    const val MAX_TIMES = 1000
    /** The intervals the sheet offers; Hermes also reads others. */
    val EVERY = listOf("5m", "15m", "30m", "1h", "6h", "1d")
    private val INTERVAL = Regex("^(?:\\d+h)?(?:\\d+m)?(?:\\d+s)?$|^\\d+(?:\\.\\d+)?\\s*(?:s|sec|secs|second|seconds|m|min|mins|minute|minutes|h|hr|hrs|hour|hours|d|day|days)$", RegexOption.IGNORE_CASE)
    private val FLAG = Regex("\\s--(?:times|until|forever|later)(?:\\s|$)")

    /** "15m" as people say it. */
    fun spoken(every: String): String {
      val n = every.dropLast(1)
      val unit = when (every.last()) { 'm' -> "minute"; 'h' -> "hour"; 'd' -> "day"; else -> "second" }
      return if (n == "1") "Every $unit" else "Every $n ${unit}s"
    }
  }
}
