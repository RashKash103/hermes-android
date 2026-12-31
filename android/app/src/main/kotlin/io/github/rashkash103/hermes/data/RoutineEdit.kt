package io.github.rashkash103.hermes.data

/**
 * A "Change this job?" card (approval kind `schedule_edit`), read from the description Hermes
 * writes for it (tools/cronjob_consent.py `approve_job_edit`, v1.1.1):
 *
 *     Change "<name>": <label>: <old> -> <new>; <label>: <old> -> <new>[; N runs already done][; next run …]
 *     Why: …
 *     [Answer before …]
 *
 * Each changed field is shown once, as what changed, rather than both whole texts.
 */
data class RoutineEdit(val name: String, val changes: List<Change>, val notes: List<String>, val why: List<String>) {
  data class Change(val label: String, val before: String, val after: String)

  companion object {
    /** The field labels Hermes' edit card uses (EDIT_CARD_FIELDS), longest first so none shadows another. */
    private val LABELS = listOf(
      "prompt", "what runs", "skills", "reads output of", "schedule", "timezone", "start delay",
      "catch-up window (minutes)", "catch up missed runs", "runs", "delivers to", "failure notices to",
      "copied into the chat's history", "monitor", "script", "tools", "workdir", "model", "state",
    ).sortedByDescending { it.length }

    private const val HEAD = "Change \""
    private const val NONE = "(none)"

    fun parse(description: String): RoutineEdit? {
      if (!description.startsWith(HEAD)) return null
      val nameEnd = description.indexOf("\": ", HEAD.length).takeIf { it > 0 } ?: return null
      val name = description.substring(HEAD.length, nameEnd)
      // The changes run until Hermes' "Why:" line; values (a prompt, a script) may span lines.
      val whyAt = description.lastIndexOf("\nWhy: ").takeIf { it > nameEnd } ?: description.length
      val body = description.substring(nameEnd + 3, whyAt)
      val tail = description.substring(whyAt).lines().map { it.trim() }.filter { it.isNotEmpty() }
      val starts = segmentStarts(body)
      if (starts.isEmpty() || starts.first() != 0) return null
      val changes = mutableListOf<Change>()
      val notes = mutableListOf<String>()
      starts.forEachIndexed { i, at ->
        val end = starts.getOrNull(i + 1)?.minus(2) ?: body.length
        val segment = body.substring(at, end)
        val label = LABELS.firstOrNull { segment.startsWith("$it: ") }
        val arrow = label?.let { segment.indexOf(" -> ", it.length + 2) } ?: -1
        if (label != null && arrow >= 0) {
          changes += Change(label, shown(segment.substring(label.length + 2, arrow)), shown(segment.substring(arrow + 4)))
        } else {
          notes += segment.trim()
        }
      }
      if (changes.isEmpty()) return null
      return RoutineEdit(name, changes, notes, tail)
    }

    private fun shown(value: String) = value.takeUnless { it == NONE }.orEmpty()

    /** Where each "label: …" or trailing note starts: after a "; " that a known label or note follows. */
    private fun segmentStarts(body: String): List<Int> {
      val starts = mutableListOf<Int>()
      if (LABELS.any { body.startsWith("$it: ") }) starts += 0
      var from = 0
      while (true) {
        val at = body.indexOf("; ", from).takeIf { it >= 0 } ?: break
        val rest = body.substring(at + 2)
        if (LABELS.any { rest.startsWith("$it: ") } || rest.startsWith("next run") || NOTE_RUNS.matchesAt(rest, 0)) starts += at + 2
        from = at + 2
      }
      return starts
    }

    private val NOTE_RUNS = Regex("""\d+ runs already done""")
  }
}

/** A word-level difference between two texts, for showing what an edit changed. */
object WordDiff {
  enum class Kind { Same, Removed, Added }

  data class Run(val kind: Kind, val text: String)

  /** Past this many words on a side, the whole text counts as replaced: the table is n×m. */
  private const val MAX_WORDS = 1_500

  fun of(before: String, after: String): List<Run> {
    val a = tokens(before)
    val b = tokens(after)
    if (a.size > MAX_WORDS || b.size > MAX_WORDS) return listOfNotNull(
      before.takeIf { it.isNotEmpty() }?.let { Run(Kind.Removed, it) },
      after.takeIf { it.isNotEmpty() }?.let { Run(Kind.Added, it) },
    )
    // Longest common subsequence of words, from the end.
    val lcs = Array(a.size + 1) { IntArray(b.size + 1) }
    for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
      lcs[i][j] = if (a[i] == b[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
    }
    val runs = mutableListOf<Run>()
    fun add(kind: Kind, word: String) {
      val last = runs.lastOrNull()
      if (last?.kind == kind) runs[runs.lastIndex] = last.copy(text = last.text + word) else runs += Run(kind, word)
    }
    var i = 0
    var j = 0
    while (i < a.size || j < b.size) {
      when {
        i < a.size && j < b.size && a[i] == b[j] -> { add(Kind.Same, a[i]); i++; j++ }
        j < b.size && (i == a.size || lcs[i][j + 1] > lcs[i + 1][j]) -> { add(Kind.Added, b[j]); j++ }
        else -> { add(Kind.Removed, a[i]); i++ }
      }
    }
    return runs
  }

  /**
   * [runs] with long unchanged stretches cut down to [context] words on each side of a change, the
   * rest as "…". A text with no change at all comes back whole.
   */
  fun condensed(runs: List<Run>, context: Int = 6): List<Run> {
    if (runs.none { it.kind != Kind.Same }) return runs
    return runs.mapIndexed { i, run ->
      if (run.kind != Kind.Same) return@mapIndexed run
      val words = tokens(run.text)
      val keepStart = if (i == 0) 0 else context
      val keepEnd = if (i == runs.lastIndex) 0 else context
      if (words.size <= keepStart + keepEnd + 2) return@mapIndexed run
      val head = words.take(keepStart).joinToString("")
      val tail = words.takeLast(keepEnd).joinToString("")
      Run(Kind.Same, if (keepEnd == 0) "$head…" else "$head… $tail")
    }
  }

  /** Words with the space after each kept on it, so runs join back into the text. */
  private fun tokens(text: String): List<String> = Regex("""\S+\s*|\s+""").findAll(text).map { it.value }.toList()
}
