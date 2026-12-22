package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.bool
import io.github.rashkash103.hermes.core.rpc.string
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.net.URLDecoder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * What a sign-in's redirect carried: the code (or the provider's error) and the state Hermes made.
 * The code is worth nothing without the PKCE verifier, which only Hermes holds.
 */
data class Redirect(val code: String?, val state: String?, val error: String?, val iss: String?) {
  companion object {
    /** The redirect in [text]: the whole address the browser ended on, or just its `?code=…&state=…` part. */
    fun parse(text: String): Redirect? {
      val t = text.trim()
      val query = when {
        t.contains('?') -> t.substringAfter('?')
        t.contains("code=") || t.contains("error=") -> t
        else -> return null
      }.substringBefore('#')
      val q = query.split('&').filter { '=' in it }.associate {
        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
      }
      val r = Redirect(q["code"]?.ifBlank { null }, q["state"]?.ifBlank { null }, q["error"]?.ifBlank { null }, q["iss"]?.ifBlank { null })
      return r.takeIf { (it.code != null || it.error != null) && it.state != null }
    }
  }
}

/** One sign-in in flight in Hermes: its session, and the provider's page to open. */
data class SignInStart(val sessionId: String, val authUrl: String) {
  /** Where the provider sends the browser back to, from the page's own address. */
  val redirectUri: String? get() = query(authUrl)["redirect_uri"]

  /** The state Hermes put in the page's address: a redirect must carry the same. */
  val state: String? get() = query(authUrl)["state"]

  companion object {
    private fun query(url: String): Map<String, String> = runCatching {
      URI(url).rawQuery.orEmpty().split('&').filter { '=' in it }.associate {
        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
      }
    }.getOrDefault(emptyMap())

    /** The phone's loopback port [redirect] names, if the browser would bring it back to this phone. */
    fun loopbackPort(redirect: String?): Int? = runCatching {
      val u = URI(redirect ?: return null)
      u.port.takeIf { u.scheme == "http" && u.host in setOf("127.0.0.1", "localhost", "[::1]", "::1") && it in 1024..65535 }
    }.getOrNull()
  }
}

/**
 * A one-shot receiver on the phone's own loopback: the browser's redirect lands here, and nowhere
 * else hears it. It answers with a page saying to go back to the app.
 */
class LoopbackCatcher private constructor(private val sockets: List<ServerSocket>) : Closeable {
  val port: Int get() = sockets.first().localPort
  val redirectUri: String get() = "http://127.0.0.1:$port/callback"

  /** Waits for the redirect; null if the catcher was closed first. */
  suspend fun await(): Redirect? = withContext(Dispatchers.IO) {
    val got = CompletableDeferred<Redirect?>()
    val threads = sockets.map { server ->
      Thread {
        while (!got.isCompleted) {
          val s = try {
            server.accept()
          } catch (_: java.io.IOException) {
            got.complete(null) // closed
            break
          }
          // A broken or silent request (a browser's speculative connection): keep listening.
          runCatching {
            s.use { s ->
              s.soTimeout = 10_000
              val line = s.getInputStream().bufferedReader().readLine().orEmpty()
              val target = line.split(' ').getOrNull(1).orEmpty()
              val redirect = Redirect.parse(target).takeIf { target.startsWith("/callback") || target.startsWith("/?") }
              val (status, heading) = when {
                redirect == null -> "404 Not Found" to "Nothing to see here."
                redirect.error != null -> "200 OK" to "Sign-in didn't finish. You can go back to Hermes."
                else -> "200 OK" to "Signed in. You can go back to Hermes."
              }
              val body = "<!doctype html><meta name=viewport content='width=device-width'><title>Hermes</title>" +
                "<body style='font-family:sans-serif;padding:2em'><h2>$heading</h2></body>"
              val bytes = body.toByteArray()
              s.getOutputStream().apply {
                write("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                write(bytes)
                flush()
              }
              if (redirect != null) got.complete(redirect)
            }
          }
        }
      }.apply {
        isDaemon = true
        start()
      }
    }
    try {
      got.await()
    } finally {
      close()
      threads.forEach { it.interrupt() }
    }
  }

  override fun close() = sockets.forEach { runCatching { it.close() } }

  companion object {
    /** Listens on [port] (0 for any free one) of 127.0.0.1, and of ::1 too when [localhost] may resolve there. */
    fun open(port: Int = 0, localhost: Boolean = false): LoopbackCatcher {
      val v4 = ServerSocket(port, 4, InetAddress.getByName("127.0.0.1"))
      val v6 = if (localhost) runCatching { ServerSocket(v4.localPort, 4, InetAddress.getByName("::1")) }.getOrNull() else null
      return LoopbackCatcher(listOfNotNull(v4, v6))
    }
  }
}

/** Hermes' sign-in to an OAuth MCP server (mcp.servers.oauth.*): Hermes runs it and keeps the tokens. */
class McpSignIn(private val gateway: Gateway) {
  /**
   * Calls Hermes once the app is connected. The browser hands the code back while the app is in
   * the background, its socket closed (push takes over), so the call waits for the user to come
   * back, and is tried again if the socket closes under it.
   */
  private suspend fun call(method: String, params: JsonObject): JsonObject {
    repeat(2) {
      kotlinx.coroutines.withTimeoutOrNull(10 * 60_000L) {
        gateway.state.first { it is io.github.rashkash103.hermes.core.rpc.ConnectionState.Connected }
      } ?: throw io.github.rashkash103.hermes.core.rpc.ConnectionClosedException()
      try {
        return gateway.call(method, params).jsonObject
      } catch (_: io.github.rashkash103.hermes.core.rpc.ConnectionClosedException) {
        // closed under the call: wait for the next connection
      }
    }
    throw io.github.rashkash103.hermes.core.rpc.ConnectionClosedException()
  }

  suspend fun start(name: String, redirectUri: String): SignInStart {
    val o = call("mcp.servers.oauth.start", buildJsonObject { put("name", name); put("client_redirect_uri", redirectUri) })
    val session = o.string("session_id")
    val url = o.string("auth_url")
    if (o.bool("ok") == false || session == null || url.isNullOrBlank()) throw RpcException(-1, o.string("error_message") ?: "Hermes didn't start the sign-in", null)
    return SignInStart(session, url)
  }

  /** Hands the redirect to Hermes; null when taken, else why not. */
  suspend fun finish(name: String, sessionId: String, r: Redirect): String? {
    val o = call(
      "mcp.servers.oauth.callback",
      buildJsonObject {
        put("name", name)
        put("session_id", sessionId)
        r.state?.let { put("state", it) }
        r.code?.let { put("code", it) }
        r.error?.let { put("error", it) }
        r.iss?.let { put("iss", it) }
      },
    )
    return if (o.bool("ok") == false) o.string("error_message") ?: "Hermes didn't take it" else null
  }

  /** pending, approved or error, with Hermes' reason for an error. */
  suspend fun poll(name: String, sessionId: String): Pair<String, String?> {
    val o = call("mcp.servers.oauth.poll", buildJsonObject { put("name", name); put("session_id", sessionId) })
    return (o.string("status") ?: "error") to o.string("error_message")
  }

  suspend fun cancel(name: String, sessionId: String) {
    runCatching { call("mcp.servers.oauth.cancel", buildJsonObject { put("name", name); put("session_id", sessionId) }) }
  }
}
