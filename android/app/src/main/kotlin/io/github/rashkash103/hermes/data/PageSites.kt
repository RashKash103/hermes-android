package io.github.rashkash103.hermes.data

import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * The internet, for one page in the preview pane: nothing until the user allows a site by name.
 *
 * The page's WebView never connects by itself. It asks here for each request, and this fetches it
 * for a site in [allowed], or notes the site in [wanted] and refuses. Only https on its usual port,
 * only reads (GET, HEAD and the OPTIONS a browser sends first), without cookies. An address on the
 * phone's own network is never reached, whatever name leads there: the check is on the address
 * connected to, at every redirect.
 */
class PageSites(
  val allowed: Set<String>,
  client: OkHttpClient = OkHttpClient(),
  private val scheme: String = "https",
  private val port: Int = 443,
  reachable: (InetAddress) -> Boolean = ::isPublic,
) {
  private val _wanted = MutableStateFlow(emptySet<String>())
  val wanted: StateFlow<Set<String>> = _wanted

  private val http = client.newBuilder()
    // A proxy would look the name up itself, past the check below.
    .proxy(Proxy.NO_PROXY)
    .dns { host -> publicOnly(host, client.dns.lookup(host), reachable) }
    .cookieJar(CookieJar.NO_COOKIES)
    .followRedirects(false)
    .followSslRedirects(false)
    .callTimeout(30, TimeUnit.SECONDS)
    .build()

  class Answer(val code: Int, val reason: String, val mime: String, val charset: String?, val headers: Map<String, String>, val body: InputStream)

  /** Fetches [url] for the page, or null when it may not be. Blocking: WebView asks on its own thread. */
  fun fetch(method: String, url: String, headers: Map<String, String>): Answer? {
    if (method !in METHODS) return null
    var at = url.toHttpUrlOrNull() ?: return null
    repeat(MAX_HOPS) {
      if (!permitted(at)) return null
      val request = Request.Builder().url(at).method(method, null).apply {
        headers.forEach { (k, v) -> if (k.lowercase() !in DROPPED_REQUEST) runCatching { header(k, v) } }
      }.build()
      val r = try {
        http.newCall(request).execute()
      } catch (_: IOException) {
        return null
      }
      if (r.code in 300..399) {
        val next = r.header("Location")?.let { at.resolve(it) }
        r.close()
        at = next ?: return null
        return@repeat
      }
      if (r.code !in 200..599) {
        r.close()
        return null
      }
      val type = r.body.contentType()
      return Answer(
        r.code, r.message.ifBlank { "OK" }, type?.let { "${it.type}/${it.subtype}" } ?: "application/octet-stream", type?.charset()?.name(),
        r.headers.filter { (k, _) -> k.lowercase() !in DROPPED_RESPONSE }.toMap(), r.body.byteStream(),
      )
    }
    return null
  }

  private fun permitted(url: HttpUrl): Boolean {
    if (url.scheme != scheme || url.port != port || !isSite(url.host)) return false
    if (url.host in allowed) return true
    _wanted.update { if (it.size < MAX_WANTED) it + url.host else it }
    return false
  }

  companion object {
    private const val MAX_HOPS = 6
    private const val MAX_WANTED = 8
    private val METHODS = setOf("GET", "HEAD", "OPTIONS")

    // X-Requested-With names this app; OkHttp unpacks compressed answers only when it asked for them.
    private val DROPPED_REQUEST = setOf("cookie", "authorization", "referer", "x-requested-with", "accept-encoding", "host", "connection")
    private val DROPPED_RESPONSE = setOf("set-cookie", "content-length", "content-encoding", "transfer-encoding", "content-security-policy")

    /** A name on the internet: never a bare address, nor a name without a dot. OkHttp gives international names in ASCII. */
    internal fun isSite(host: String): Boolean =
      '.' in host && ':' !in host && !host.endsWith(".local") && !host.endsWith(".localhost") && !host.substringAfterLast('.').all { it.isDigit() }

    internal fun publicOnly(host: String, found: List<InetAddress>, reachable: (InetAddress) -> Boolean): List<InetAddress> =
      found.filter(reachable).ifEmpty { throw UnknownHostException("$host isn't on the internet") }

    /** Not this phone, its local network, a VPN's or carrier's private range, or a reserved address. */
    internal fun isPublic(a: InetAddress): Boolean {
      if (a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress) return false
      val b = a.address.map { it.toInt() and 0xff }
      return when (a) {
        is Inet4Address -> !(b[0] == 0 || b[0] >= 240 || (b[0] == 100 && b[1] in 64..127) || (b[0] == 198 && b[1] in 18..19) || (b[0] == 192 && b[1] == 0 && b[2] == 0))
        // Global unicast only (2000::/3), less 6to4 and Teredo, which carry an IPv4 address inside;
        // and NAT64, which carries one too and is how an IPv6-only network reaches IPv4.
        is Inet6Address -> when {
          b[0] == 0 && b[1] == 0x64 && b[2] == 0xff && b[3] == 0x9b && b.subList(4, 12).all { it == 0 } ->
            isPublic(InetAddress.getByAddress(a.address.copyOfRange(12, 16)))
          else -> b[0] and 0xe0 == 0x20 && !(b[0] == 0x20 && b[1] == 0x02) && !(b[0] == 0x20 && b[1] == 0x01 && b[2] == 0 && b[3] == 0)
        }
        else -> false
      }
    }
  }
}

/** The sites allowed for each page, by its exact content, until the app restarts: a page that changes asks again. */
object AllowedSites {
  private val byPage = HashMap<String, Set<String>>()

  @Synchronized fun of(html: String): Set<String> = byPage[key(html)].orEmpty()

  @Synchronized fun allow(html: String, sites: Set<String>): Set<String> = (of(html) + sites).also { byPage[key(html)] = it }

  private fun key(html: String) =
    java.security.MessageDigest.getInstance("SHA-256").digest(html.toByteArray()).joinToString("") { "%02x".format(it) }
}
