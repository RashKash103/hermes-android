package io.github.rashkash103.hermes.ui.artifacts

/** What a reply's fenced block can be shown as. */
enum class ArtifactKind(val label: String, val tags: Set<String>) {
  Mermaid("Diagram", setOf("mermaid")),
  VegaLite("Chart", setOf("vega-lite", "vegalite")),
  Vega("Chart", setOf("vega")),
  Svg("Image", setOf("svg")),
  Html("Web page", setOf("html")),
  ;

  companion object {
    fun of(tag: String): ArtifactKind? = tag.lowercase().let { t -> entries.firstOrNull { t in it.tags } }
  }
}

/** A block a reply can show rendered: what it is, its own text, and a title if it names one. */
data class Artifact(val kind: ArtifactKind, val source: String) {
  val title: String = titleOf(kind, source) ?: kind.label

  /** The kind, unless the title already says it, and for a diagram which sort. */
  val subtitle: String = listOfNotNull(
    kind.label.takeIf { it != title },
    if (kind == ArtifactKind.Mermaid) source.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("%%") && !it.startsWith("---") }?.substringBefore(' ') else null,
  ).joinToString(" · ").ifEmpty { kind.label }

  private companion object {
    private val htmlTitle = Regex("<title[^>]*>([^<]{1,120})</title>", RegexOption.IGNORE_CASE)
    private val jsonTitle = Regex("\"(?:title|description)\"\\s*:\\s*\"([^\"]{1,120})\"")
    private val mermaidTitle = Regex("^\\s*title\\s*:?\\s*(.{1,120})$", RegexOption.MULTILINE)

    fun titleOf(kind: ArtifactKind, source: String): String? = when (kind) {
      ArtifactKind.Html, ArtifactKind.Svg -> htmlTitle.find(source)?.groupValues?.get(1)
      ArtifactKind.VegaLite, ArtifactKind.Vega -> jsonTitle.find(source)?.groupValues?.get(1)
      ArtifactKind.Mermaid -> mermaidTitle.find(source)?.groupValues?.get(1)
    }?.trim()?.takeIf { it.isNotEmpty() }
  }
}

/** A stretch of a reply: Markdown as written, or a block shown as an artifact. */
sealed interface ReplyPart {
  data class Text(val markdown: String) : ReplyPart
  data class Block(val artifact: Artifact) : ReplyPart
}

object ArtifactBlocks {
  private val open = Regex("^ {0,3}```\\s*([A-Za-z-]+)\\s*$")
  private val close = Regex("^ {0,3}```\\s*$")

  /**
   * Splits a reply into Markdown and the closed fences of a kind it can show. A fence still being
   * written stays Markdown until it closes, so a streaming reply doesn't flicker into a card.
   */
  fun split(text: String): List<ReplyPart> {
    if ("```" !in text) return listOf(ReplyPart.Text(text))
    val lines = text.lines()
    val parts = ArrayList<ReplyPart>()
    val prose = StringBuilder()
    var i = 0
    var inOtherFence = false
    while (i < lines.size) {
      val line = lines[i]
      val kind = if (inOtherFence) null else open.matchEntire(line)?.groupValues?.get(1)?.let(ArtifactKind::of)
      if (kind != null) {
        val end = (i + 1 until lines.size).firstOrNull { close.matches(lines[it]) }
        if (end != null) {
          val source = lines.subList(i + 1, end).joinToString("\n")
          if (source.isNotBlank()) {
            flush(prose, parts)
            parts += ReplyPart.Block(Artifact(kind, source))
            i = end + 1
            continue
          }
        }
      }
      // Any other fence: keep its body as Markdown, and don't look for artifacts inside it.
      if (inOtherFence) {
        if (close.matches(line)) inOtherFence = false
      } else if (line.trimStart().startsWith("```")) {
        inOtherFence = true
      }
      prose.append(line).append('\n')
      i++
    }
    flush(prose, parts)
    return parts
  }

  private fun flush(prose: StringBuilder, parts: MutableList<ReplyPart>) {
    val text = prose.toString().trim('\n')
    if (text.isNotBlank()) parts += ReplyPart.Text(text)
    prose.clear()
  }
}
