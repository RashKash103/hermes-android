package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.RpcException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** A GitHub pull request as a card shows it: what Hermes read of it with its own GitHub access. */
data class PullRequest(
  val url: String,
  val repo: String,
  val number: Int,
  val title: String,
  /** open, draft, merged or closed. */
  val state: String,
  val author: String,
  val additions: Int,
  val deletions: Int,
  val files: Int,
  val comments: Int,
  val checks: Checks?,
) {
  data class Checks(val passed: Int, val failed: Int, val running: Int) {
    val total: Int get() = passed + failed + running
  }

  companion object {
    private val LINK = Regex("""https://github\.com/[A-Za-z0-9-]{1,39}/[A-Za-z0-9._-]{1,100}/pull/\d{1,9}(?![\d/])""")

    /** The GitHub pull requests [text] links to, first [max], each once. */
    fun linksIn(text: String, max: Int = 3): List<String> =
      LINK.findAll(text).map { it.value }.filterNot { it.split('/')[4] in setOf(".", "..") }.distinctBy { it.lowercase() }.take(max).toList()

    fun of(o: JsonObject): PullRequest? = runCatching {
      fun s(k: String) = o[k]?.jsonPrimitive?.content.orEmpty()
      fun n(k: String) = o[k]?.jsonPrimitive?.intOrNull ?: 0
      val checks = (o["checks"] as? JsonObject)?.let { c ->
        Checks(c["passed"]!!.jsonPrimitive.int, c["failed"]!!.jsonPrimitive.int, c["running"]!!.jsonPrimitive.int)
      }
      PullRequest(s("url"), s("repo"), n("number"), s("title"), s("state"), s("author"), n("additions"), n("deletions"), n("files"), n("comments"), checks)
    }.getOrNull()?.takeIf { it.url.startsWith("https://github.com/") && it.number > 0 }
  }
}

/**
 * Pull requests read through the hermes-android plugin, kept for a minute so a thread scrolled
 * back and forth asks once. Null for a Hermes without the plugin's read.
 */
class PullRequests(private val gateway: Gateway, private val now: () -> Long = System::currentTimeMillis) {
  private val kept = HashMap<String, Pair<Long, Result<PullRequest>>>()
  private val lock = Mutex()

  /** Without asking Hermes: what was read last, if anything. */
  fun peek(url: String): Result<PullRequest>? = synchronized(kept) { kept[url.lowercase()]?.second }

  suspend fun load(url: String): Result<PullRequest> = lock.withLock {
    val key = url.lowercase()
    synchronized(kept) { kept[key] }?.takeIf { now() - it.first < KEEP_MS }?.let { return it.second }
    val result = try {
      val reply = gateway.call(METHOD, buildJsonObject { put("url", url) }).jsonObject
      reply["error"]?.jsonPrimitive?.content?.let { Result.failure(IllegalStateException(it)) }
        ?: PullRequest.of(reply)?.let { Result.success(it) }
        ?: Result.failure(IllegalStateException("Hermes' answer had no pull request in it."))
    } catch (e: RpcException) {
      Result.failure(IllegalStateException(if (e.code == -32601) "Pull request cards need a newer bridge." else "Hermes couldn't read it."))
    } catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    } catch (e: Exception) {
      // Offline, or an answer of the wrong shape: not kept, so the next look asks again.
      return Result.failure(IllegalStateException("Hermes couldn't read it."))
    }
    synchronized(kept) {
      kept[key] = now() to result
      if (kept.size > MAX_KEPT) kept.remove(kept.keys.first())
    }
    result
  }

  private companion object {
    const val METHOD = "plugin.hermes-android.pull_request"
    const val KEEP_MS = 60_000L
    const val MAX_KEPT = 100
  }
}
