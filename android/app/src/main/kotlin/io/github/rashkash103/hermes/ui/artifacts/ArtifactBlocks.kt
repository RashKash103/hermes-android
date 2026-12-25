package io.github.rashkash103.hermes.ui.artifacts

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.data.ToolStatus
import io.github.rashkash103.hermes.data.TranscriptItem
import kotlinx.serialization.json.JsonObject

/** What a reply's fenced block can be shown as. */
enum class ArtifactKind(val label: String, val tags: Set<String>) {
  Mermaid("Diagram", setOf("mermaid")),
  VegaLite("Chart", setOf("vega-lite", "vegalite")),
  Vega("Chart", setOf("vega")),
  Svg("Image", setOf("svg")),
  Html("Web page", setOf("html")),
  /** Only from the show_artifact tool: a fenced markdown or csv block is just text. */
  Markdown("Document", emptySet()),
  Csv("Table", emptySet()),
  /** Native Material sections from JSON (Dashboard); from the tool, or a fenced dashboard block. */
  Dashboard("Dashboard", setOf("dashboard")),
  /** A `::preview` page drawn inside the reply, as Hermes Desktop's inline frame: never from a fence. */
  Widget("Page", emptySet()),
  ;

  companion object {
    fun of(tag: String): ArtifactKind? = tag.lowercase().let { t -> entries.firstOrNull { t in it.tags } }

    /** The kinds the hermes-android plugin's show_artifact tool takes. */
    fun ofTool(kind: String?): ArtifactKind? = when (kind) {
      "markdown" -> Markdown
      "html" -> Html
      "mermaid" -> Mermaid
      "vega-lite" -> VegaLite
      "svg" -> Svg
      "csv" -> Csv
      "dashboard" -> Dashboard
      else -> null
    }
  }
}

/** A block a reply can show rendered: what it is, its own text, and a title if it names one. */
data class Artifact(
  val kind: ArtifactKind,
  val source: String,
  private val givenTitle: String? = null,
  /** Which revision of a show_artifact artifact this is; 1 for the first and for fenced blocks. */
  val version: Int = 1,
  /** The show_artifact id, shared by its versions; null for a fenced block. */
  val id: String? = null,
  /** Set when it's a dashboard with a script that redraws it, as the plugin last said. */
  val live: io.github.rashkash103.hermes.data.LiveSpec? = null,
  /** The thread Hermes last showed it in, as the plugin noted: where its forms send. */
  val thread: String? = null,
) {
  /** What a pin follows: the tool's id, so a pin shows the newest version; else the block itself. */
  val pinId: String
    get() = id?.let { "tool:$it" } ?: ("block:" + java.security.MessageDigest.getInstance("SHA-256")
      .digest((kind.name + "\n" + source).toByteArray()).take(12).joinToString("") { "%02x".format(it) })

  val title: String = givenTitle?.trim()?.takeIf { it.isNotEmpty() } ?: titleOf(kind, source) ?: kind.label

  /** The kind, unless the title already says it, and for a diagram which sort. */
  val subtitle: String = listOfNotNull(
    kind.label.takeIf { it != title },
    "Version $version".takeIf { version > 1 },
    if (kind == ArtifactKind.Mermaid) source.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("%%") && !it.startsWith("---") }?.substringBefore(' ') else null,
  ).joinToString(" · ").ifEmpty { kind.label }

  private companion object {
    private val htmlTitle = Regex("<title[^>]*>([^<]{1,120})</title>", RegexOption.IGNORE_CASE)
    private val jsonTitle = Regex("\"(?:title|description)\"\\s*:\\s*\"([^\"]{1,120})\"")
    private val mermaidTitle = Regex("^\\s*title\\s*:?\\s*(.{1,120})$", RegexOption.MULTILINE)

    fun titleOf(kind: ArtifactKind, source: String): String? = when (kind) {
      ArtifactKind.Html, ArtifactKind.Svg, ArtifactKind.Widget -> htmlTitle.find(source)?.groupValues?.get(1)
      ArtifactKind.VegaLite, ArtifactKind.Vega -> jsonTitle.find(source)?.groupValues?.get(1)
      ArtifactKind.Mermaid -> mermaidTitle.find(source)?.groupValues?.get(1)
      ArtifactKind.Markdown -> source.lineSequence().firstOrNull { it.startsWith("# ") }?.removePrefix("# ")
      ArtifactKind.Csv -> null
      ArtifactKind.Dashboard -> io.github.rashkash103.hermes.ui.artifacts.Dashboard.parse(source)?.title
    }?.trim()?.takeIf { it.isNotEmpty() }
  }
}

/** A stretch of a reply: Markdown as written, a block shown as an artifact, or a directive. */
sealed interface ReplyPart {
  data class Text(val markdown: String) : ReplyPart
  data class Block(val artifact: Artifact) : ReplyPart
  data class Directive(val directive: TranscriptDirective) : ReplyPart
}

/** A `::name{key="value"}` transcript directive, as Hermes Desktop parses it. */
data class TranscriptDirective(val name: String, val attrs: Map<String, String>, val source: String)

/**
 * Hermes' transcript directives (apps/desktop/src/lib/transcript-directives.ts): `::name` or
 * `::name{key="value" ...}` wherever a word starts. Only a name the app draws becomes one; any
 * other stays the text it is, as on the desktop. Attributes are untrusted model output.
 */
object TranscriptDirectives {
  /** Core's ::preview, and the catalog plugins' directives the app draws natively. */
  val NAMES = setOf("preview", "followups", "echarts", "workflow", "cloud-file", "avatar")
  private const val BODY_MAX = 2048
  private val SEGMENT = Regex("(?<=^|\\s)::([a-z][a-z0-9-]{0,63})(?:\\{([^{}]{0,$BODY_MAX})\\})?")
  private val ATTR = Regex("([a-zA-Z][\\w-]{0,63})=(?:\"([^\"]*)\"|'([^']*)')")
  private val AUTOLINK = Regex("^<(https?://[^<>\\s]+)>$", RegexOption.IGNORE_CASE)

  fun attrs(body: String?): Map<String, String> = buildMap {
    ATTR.findAll(body.orEmpty()).forEach { m ->
      val value = m.groups[2]?.value ?: m.groups[3]?.value.orEmpty()
      put(m.groupValues[1].lowercase(), AUTOLINK.matchEntire(value)?.groupValues?.get(1) ?: value)
    }
  }

  /** [line] as prose and directives in order, or null when it holds none the app draws. */
  fun segment(line: String): List<Any>? {
    if ("::" !in line || line.length > 4800) return null
    val out = ArrayList<Any>()
    var cursor = 0
    for (m in SEGMENT.findAll(line)) {
      val name = m.groupValues[1]
      val end = m.range.last + 1
      // A brace the pattern refused (unclosed, too long) is half a directive: leave it as text.
      if (m.groups[2] == null && end < line.length && line[end] == '{') continue
      if (name !in NAMES) continue
      if (m.range.first > cursor) out += line.substring(cursor, m.range.first)
      out += TranscriptDirective(name, attrs(m.groups[2]?.value), m.value)
      cursor = end
    }
    if (out.none { it is TranscriptDirective }) return null
    if (cursor < line.length) out += line.substring(cursor)
    return out
  }
}

object ArtifactBlocks {
  private val open = Regex("^ {0,3}```\\s*([A-Za-z-]+)\\s*$")
  private val close = Regex("^ {0,3}```\\s*$")

  /**
   * Splits a reply into Markdown and the closed fences of a kind it can show. A fence still being
   * written stays Markdown until it closes, so a streaming reply doesn't flicker into a card.
   */
  fun split(text: String): List<ReplyPart> {
    if ("```" !in text && "::" !in text) return listOf(ReplyPart.Text(text))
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
      } else {
        val segments = TranscriptDirectives.segment(line)
        if (segments != null) {
          for (seg in segments) {
            if (seg is TranscriptDirective) {
              // A desktop overlay: nothing to draw, and no gap for it.
              if (seg.name == "avatar") continue
              flush(prose, parts)
              parts += ReplyPart.Directive(seg)
            } else if ((seg as String).isNotBlank()) {
              prose.append(seg.trim())
            }
          }
          prose.append('\n')
          i++
          continue
        }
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

/**
 * Hermes' desktop_preview tool, as Desktop draws it: a card for what the call opened. From the call
 * itself, which the stored transcript keeps; the preview.open event is only heard live.
 */
object PreviewCalls {
  const val TOOL = "desktop_preview"
  private val DOMAIN = Regex("^[\\w-]+(\\.[\\w-]+)*\\.[a-z]{2,}(:\\d+)?(/.*)?$", RegexOption.IGNORE_CASE)
  private val FILE = Regex("\\.(html?|png|jpe?g|gif|webp)$", RegexOption.IGNORE_CASE)

  fun of(tool: TranscriptItem.Tool): TranscriptItem.Preview? {
    if (tool.name != TOOL || tool.status == ToolStatus.Failed || tool.args?.string("action") != "open") return null
    if (tool.output?.contains("\"error\"") == true) return null
    val given = tool.args.string("url")?.trim()?.trim('`')?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    // Hermes completes a bare domain the same way (tools/open_preview_tool.py).
    val url = if (!isFile(given) && DOMAIN.matches(given)) "https://$given" else given
    return TranscriptItem.Preview(tool.key, url, tool.args.string("label")?.ifBlank { null } ?: url.trimEnd('/').substringAfterLast('/').ifEmpty { url })
  }

  /** A page or picture on the Hermes host, which the plugin can hand over. */
  fun isFile(target: String): Boolean = (!target.contains("://") || target.startsWith("file://")) && FILE.containsMatchIn(target)
}

/**
 * The hermes-android plugin's show_artifact tool (bridge/internal/hermesplugin): the app draws the
 * call from its arguments, which Hermes keeps in the stored transcript too.
 */
object ToolArtifacts {
  const val TOOL = "show_artifact"

  /**
   * The call as an artifact, or null when it isn't one or failed (it then shows as a tool).
   *
   * A kept artifact (one a script or plugin writes itself, shown by id) comes with no content:
   * [Artifact.source] is empty, and the app reads it from the plugin's copy. It is a show_artifact
   * call with an id and no content, or any tool whose result names one, {"artifact": {"id", "kind"}}.
   */
  fun of(tool: TranscriptItem.Tool, version: Int = 1): Artifact? {
    if (tool.status == ToolStatus.Failed) return null
    if (tool.name != TOOL) return named(tool, version)
    val args = tool.args ?: return null
    if (args.string("content").isNullOrBlank()) return kept(tool, args, version)
    val kind = ArtifactKind.ofTool(args.string("kind")) ?: return null
    val content = args.string("content")?.takeIf { it.isNotBlank() } ?: return null
    if (tool.output?.contains("\"error\"") == true) return null
    return Artifact(kind, content, args.string("title"), version, id(args))
  }

  private val ID = Regex("[A-Za-z0-9_-]{1,64}")

  private fun resultArtifact(tool: TranscriptItem.Tool): JsonObject? {
    // Small JSON results only: this runs for every tool row drawn.
    val out = tool.output?.takeIf { it.length <= 4096 && it.trimStart().startsWith("{") } ?: return null
    return runCatching { GatewayJson.parseToJsonElement(out) as? JsonObject }.getOrNull()?.get("artifact") as? JsonObject
  }

  /** Another tool whose result names a kept artifact. */
  private fun named(tool: TranscriptItem.Tool, version: Int): Artifact? {
    val a = resultArtifact(tool) ?: return null
    val id = a.string("id")?.takeIf { it.matches(ID) } ?: return null
    val kind = ArtifactKind.ofTool(a.string("kind")) ?: return null
    return Artifact(kind, "", a.string("title") ?: id, version, id)
  }

  /**
   * show_artifact by id alone. Hermes' stored transcript keeps a call's arguments, not its result,
   * so the id comes from the arguments; the result (when there is one) gives the kind and title
   * until the content is read.
   */
  private fun kept(tool: TranscriptItem.Tool, args: JsonObject, version: Int): Artifact? {
    if (tool.output?.contains("\"error\"") == true) return null
    // A dashboard its script draws has no content either, and maybe no id: the plugin names it by its title.
    val drawn = args["refresh"] is JsonObject && !args.string("title").isNullOrBlank()
    val id = args.string("id")?.takeIf { it.matches(ID) } ?: if (drawn) id(args) else return null
    val a = resultArtifact(tool)
    val kind = ArtifactKind.ofTool(args.string("kind")) ?: ArtifactKind.ofTool(a?.string("kind")) ?: ArtifactKind.Dashboard
    return Artifact(kind, "", args.string("title") ?: a?.string("title") ?: id, version, id)
  }

  /** The id the plugin gives it: the one passed, cleaned, else a slug of the title. */
  fun id(args: JsonObject): String {
    args.string("id")?.filter { it.isLetterOrDigit() || it == '-' || it == '_' }?.take(64)?.takeIf { it.isNotEmpty() }?.let { return it }
    val title = args.string("title").orEmpty().lowercase()
    val slug = title.map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").trim().split(Regex("\\s+"))
      .filter { it.isNotEmpty() }.joinToString("-").take(40).trim('-')
    return slug.ifEmpty { "artifact" }
  }

  /**
   * The keys of kept-artifact calls a later one in the thread made old: they all show the same
   * live artifact, so only the newest shows as its card, the rest as tool rows.
   */
  fun superseded(items: List<TranscriptItem>): Set<String> {
    val newest = HashMap<String, String>()
    val out = HashSet<String>()
    for (item in items) {
      if (item !is TranscriptItem.Tool) continue
      val id = of(item)?.takeIf { it.source.isEmpty() }?.id ?: continue
      newest.put(id, item.key)?.let { out += it }
    }
    return out
  }

  /** Each artifact call's version in the thread, by tool key: the nth call with an id is version n. */
  fun versions(items: List<TranscriptItem>): Map<String, Int> {
    val seen = HashMap<String, Int>()
    val out = HashMap<String, Int>()
    for (item in items) {
      if (item !is TranscriptItem.Tool) continue
      val id = of(item)?.id ?: continue
      val n = (seen[id] ?: 0) + 1
      seen[id] = n
      out[item.key] = n
    }
    return out
  }
}

