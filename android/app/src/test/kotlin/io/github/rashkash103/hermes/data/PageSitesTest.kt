package io.github.rashkash103.hermes.data

import java.net.InetAddress
import java.net.UnknownHostException
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PageSitesTest {
  private val server = MockWebServer()

  @Before fun start() = server.start()

  @After fun stop() = server.close()

  /** Every name leads to the mock server, which is on this machine: [local] says whether that counts as reachable. */
  private fun sites(vararg allowed: String, local: Boolean = true) = PageSites(
    allowed.toSet(), OkHttpClient.Builder().dns(Dns { listOf(InetAddress.getLoopbackAddress()) }).build(), "http", server.port,
  ) { local }

  private fun url(host: String, path: String = "/") = "http://$host:${server.port}$path"

  @Test
  fun aSiteIsNamedAndRefusedUntilAllowed() {
    val s = sites("api.weather.test")
    assertNull(s.fetch("GET", url("evil.test", "/?q=secret"), emptyMap()))
    assertEquals(setOf("evil.test"), s.wanted.value)
    assertEquals(0, server.requestCount)
  }

  @Test
  fun anAllowedSiteIsReadWithoutCookiesOrTheAppsName() {
    server.enqueue(
      MockResponse.Builder().code(404).setHeader("Content-Type", "application/json; charset=utf-8").setHeader("Set-Cookie", "a=1")
        .setHeader("Access-Control-Allow-Origin", "*").body("{}").build(),
    )
    val a = sites("localhost.test").fetch("GET", url("localhost.test", "/x"), mapOf("Cookie" to "c", "X-Requested-With" to "app", "Accept" to "application/json"))!!
    assertEquals(404, a.code)
    assertEquals("application/json", a.mime)
    assertEquals("{}", a.body.reader().readText())
    assertEquals("*", a.headers.entries.first { it.key.equals("Access-Control-Allow-Origin", true) }.value)
    assertTrue(a.headers.keys.none { it.equals("Set-Cookie", true) })
    val sent = server.takeRequest().headers
    assertEquals("application/json", sent["Accept"])
    assertNull(sent["Cookie"])
    assertNull(sent["X-Requested-With"])
  }

  @Test
  fun aRedirectElsewhereAsksForThatSiteToo() {
    server.enqueue(MockResponse.Builder().code(302).setHeader("Location", url("tracker.test", "/t")).build())
    val s = sites("ok.test")
    assertNull(s.fetch("GET", url("ok.test"), emptyMap()))
    assertEquals(setOf("tracker.test"), s.wanted.value)
    assertEquals(1, server.requestCount)
  }

  @Test
  fun aNameThatLeadsHomeIsNeverReached() {
    assertNull(sites("router.test", local = false).fetch("GET", url("router.test"), emptyMap()))
    assertEquals(0, server.requestCount)
    val mixed = listOf(InetAddress.getByName("192.168.1.1"), InetAddress.getByName("93.184.215.14"))
    assertEquals(mixed.drop(1), PageSites.publicOnly("x.test", mixed, PageSites::isPublic))
    assertThrows(UnknownHostException::class.java) { PageSites.publicOnly("x.test", mixed.take(1), PageSites::isPublic) }
  }

  @Test
  fun onlyReadsOverHttpsToNamedSites() {
    val s = PageSites(emptySet())
    assertNull(s.fetch("POST", "https://a.test/", emptyMap()))
    for (u in listOf("http://a.test/", "https://a.test:8443/", "https://192.168.1.1/", "https://2130706433/", "https://[::1]/", "https://localhost/", "https://nas.local/", "https://router/", "file:///etc/passwd")) {
      assertNull(u, s.fetch("GET", u, emptyMap()))
    }
    assertEquals(emptySet<String>(), s.wanted.value)
  }

  @Test
  fun privateAndReservedAddressesArentPublic() {
    for (a in listOf(
      "127.0.0.1", "10.1.2.3", "172.16.0.1", "192.168.0.10", "169.254.169.254", "100.64.0.1", "100.127.1.1", "0.0.0.0", "0.1.2.3", "224.0.0.1", "255.255.255.255",
      "::1", "::", "fe80::1", "fd00::1", "fc00::1", "ff02::1", "2002:c0a8:101::1", "2001:0:1::1", "64:ff9b::c0a8:101", "64:ff9b:1::1", "::ffff:192.168.1.1",
    )) assertFalse(a, PageSites.isPublic(InetAddress.getByName(a)))
    for (a in listOf("1.1.1.1", "100.128.0.1", "172.32.0.1", "2606:4700::1111", "2001:4860:4860::8888", "64:ff9b::101:101")) {
      assertTrue(a, PageSites.isPublic(InetAddress.getByName(a)))
    }
  }

  @Test
  fun aPageThatChangesAsksAgain() {
    AllowedSites.allow("<p>one</p>", setOf("a.test"))
    assertEquals(setOf("a.test", "b.test"), AllowedSites.allow("<p>one</p>", setOf("b.test")))
    assertEquals(emptySet<String>(), AllowedSites.of("<p>two</p>"))
  }
}
