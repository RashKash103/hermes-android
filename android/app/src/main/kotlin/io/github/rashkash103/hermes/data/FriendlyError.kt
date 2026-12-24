package io.github.rashkash103.hermes.data

/**
 * An error from Hermes or a provider, said plainly: [summary] for the person, [link] to act on
 * when the error names one, and [detail], the error as it came, when the summary isn't all of it.
 */
data class FriendlyError(val summary: String, val link: Link? = null, val detail: String? = null) {
  data class Link(val label: String, val url: String)

  companion object {
    private val URL = Regex("""https://[^\s'"<>()\[\]{}]+""")
    private val QUOTED_MESSAGE = Regex("""['"]message['"]\s*:\s*(['"])(.+?)\1\s*[,}]""")
    private val STATUS = Regex("""(?:Error code|status(?: code)?|HTTP)[:\s]+(\d{3})""", RegexOption.IGNORE_CASE)

    /** Providers as errors name them, and as people do. */
    private val PROVIDERS = linkedMapOf(
      "openai" to "OpenAI", "elevenlabs" to "ElevenLabs", "anthropic" to "Anthropic", "openrouter" to "OpenRouter",
      "gemini" to "Google", "google" to "Google", "xai" to "xAI", "x.ai" to "xAI", "mistral" to "Mistral",
      "minimax" to "MiniMax", "deepinfra" to "DeepInfra", "deepseek" to "DeepSeek", "groq" to "Groq", "nous" to "Nous",
    )

    /** Whether [text] reads as an error as a program wrote it, not a sentence for a person. */
    fun isRaw(text: String): Boolean =
      Regex("""\{['"]|Error code|Traceback|status_code|[A-Za-z]+Error:|https://""").containsMatchIn(text) || text.length > 240

    fun of(raw: String): FriendlyError {
      val text = raw.trim()
      if (text.isEmpty()) return FriendlyError("Something went wrong.")
      val lower = text.lowercase()
      val who = provider(lower)
      val status = STATUS.find(text)?.groupValues?.get(1)?.toIntOrNull()
      val url = URL.findAll(text).map { it.value.trimEnd('.', ',', ';', ':', '!', '?') }.firstOrNull()
      val message = QUOTED_MESSAGE.find(text)?.groupValues?.get(2)
      val name = who ?: "The provider"
      fun has(vararg words: String) = words.any { it in lower }

      val (summary, label) = when {
        has("insufficient_quota", "credit_balance", "no credits", "credits remaining", "out of credits", "billing_hard_limit", "payment required") ||
          status == 402 -> "$name has no credits left. Add some, then try again." to "Add credits"
        has("invalid_api_key", "incorrect api key", "invalid api key", "invalid x-api-key", "api key not valid", "unauthorized", "authentication") ||
          status == 401 -> "$name didn't accept the key. Replace it in Settings > API keys." to null
        status == 403 || has("permission denied", "forbidden") -> "$name refused: this key isn't allowed to do that." to null
        has("rate_limit", "rate limit", "too many requests") || status == 429 -> "$name is getting too many requests. Try again in a minute." to null
        has("model_not_found", "does not exist", "not found") && who != null -> "$name doesn't have that model or voice." to null
        has("timed out", "timeout", "deadline exceeded") -> (who?.let { "$it took too long to answer. Try again." } ?: "That took too long. Try again.") to null
        has("connection refused", "connection error", "name or service not known", "temporary failure in name resolution", "network is unreachable") ->
          (who?.let { "Hermes couldn't reach $it." } ?: "Couldn't connect. Try again.") to null
        has("overloaded", "service unavailable") || status == 503 || status == 529 -> "$name is overloaded right now. Try again soon." to null
        message != null -> sentence(message) to null
        else -> sentence(firstLine(text)) to null
      }
      val link = url?.let { Link(label ?: linkLabel(it), it) }
      return FriendlyError(summary, link, text.takeIf { it != summary })
    }

    private fun provider(lower: String): String? {
      // "TTS generation failed (openai)": the provider Hermes names wins over any mentioned later.
      Regex("""\(([a-z.]+)\)""").find(lower)?.groupValues?.get(1)?.let { PROVIDERS[it] }?.let { return it }
      return PROVIDERS.entries.firstOrNull { (k, _) -> Regex("""\b${Regex.escape(k)}\b""").containsMatchIn(lower) }?.value
    }

    private fun firstLine(text: String) = text.lineSequence().first().substringBefore(" - {").substringBefore(": {").trim()

    private fun sentence(s: String): String {
      val t = s.trim().removeSuffix(".").let { URL.replace(it, "").replace(Regex("""\s+(at|on|here)\s*$"""), "").trim() }
      val cut = if (t.length > 200) t.take(197).trimEnd() + "…" else t
      return cut.replaceFirstChar { it.uppercase() } + if (cut.endsWith("…")) "" else "."
    }

    private fun linkLabel(url: String) = "Open " + url.removePrefix("https://").substringBefore('/').removePrefix("www.")
  }
}

/** "a", "a and b", "a, b and c". */
internal fun joinedWithAnd(items: List<String>): String = when (items.size) {
  0 -> ""
  1 -> items[0]
  else -> items.dropLast(1).joinToString(", ") + " and " + items.last()
}
