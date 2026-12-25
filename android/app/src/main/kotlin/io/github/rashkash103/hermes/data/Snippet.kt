package io.github.rashkash103.hermes.data

/**
 * The first line of a message as plain text, for a list row. Hermes sends a row's `last_reply` and
 * `preview` with each newline made a space, cut to 60 characters (`_shape_preview`,
 * persistence/sqlite/_state/common.py), so a paragraph break arrives as two spaces: the text is cut
 * there. Markdown is dropped, also where the cut left it unclosed.
 */
object Snippet {
  private val BREAK = Regex("\\s*\\n\\s*|\\s{2,}")
  private val FENCE = Regex("```[\\w+-]*")
  private val RULE = Regex("^([-*_])(\\s*\\1){2,}$")
  private val DIRECTIVE = Regex("(^|\\s)::[a-z][a-z0-9-]*\\{[^{}]*(\\}|$)")
  private val LINE_MARK = Regex("^(#{1,6}\\s+|>\\s*|[-*+]\\s+(\\[[ xX]]\\s+)?)+")
  private val LINK = Regex("!?\\[([^\\[\\]]*)]\\([^()\\s]*(\\s+\"[^\"]*\")?(\\)|$)")
  private val CODE = Regex("`([^`]+)`")
  private val EMPHASIS = listOf(
    Regex("(?<![\\w*])\\*{1,3}(?=\\S)([^*]+?)(?<=\\S)\\*{1,3}(?![\\w*])"),
    Regex("(?<![\\w_])_{1,3}(?=\\S)(.+?)(?<=\\S)_{1,3}(?![\\w_])"),
    Regex("~~(?=\\S)(.+?)(?<=\\S)~~"),
  )
  private val UNCLOSED = Regex("(?<!\\S)(\\*{1,3}|_{2,3}|~~|`)(?=[^\\s*_~`][^*~`]*\\.\\.\\.$)")

  /**
   * [text] as Hermes shapes a row's `last_reply` (`_shape_preview`): newlines made spaces, cut to 60
   * characters with "...". A reply the phone read itself then shows as Hermes' list shows it.
   */
  fun shaped(text: String): String {
    val flat = text.trim().replace('\n', ' ').replace('\r', ' ')
    return if (flat.length > HERMES_PREVIEW) flat.take(HERMES_PREVIEW) + "..." else flat
  }

  private const val HERMES_PREVIEW = 60

  fun of(text: String): String =
    text.trim().split(BREAK).firstNotNullOfOrNull { line -> plain(line).takeIf { it.isNotEmpty() } }.orEmpty()

  private fun plain(line: String): String {
    if (RULE.matches(line)) return ""
    val s = line.replace(FENCE, "").replace(DIRECTIVE, " ").trim().replace(LINE_MARK, "").replace(LINK, "$1")
    // Code keeps its own asterisks and underscores.
    val out = StringBuilder()
    var at = 0
    for (code in CODE.findAll(s)) {
      out.append(s, at, code.range.first).append(MARK)
      at = code.range.last + 1
    }
    var prose = out.append(s, at, s.length).toString()
    EMPHASIS.forEach { prose = prose.replace(it, "$1") }
    prose = prose.replace(UNCLOSED, "")
    val codes = CODE.findAll(s).map { it.groupValues[1] }.iterator()
    return buildString { prose.forEach { if (it == MARK && codes.hasNext()) append(codes.next()) else append(it) } }.trim()
  }

  private const val MARK = '\uE000'
}
