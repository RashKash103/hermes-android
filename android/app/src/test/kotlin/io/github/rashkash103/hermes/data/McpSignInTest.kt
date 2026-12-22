package io.github.rashkash103.hermes.data

import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpSignInTest {
  @Test
  fun readsAPastedRedirectWholeOrInPart() {
    val want = Redirect("4/0Ab c", "s1", null, null)
    assertEquals(want, Redirect.parse("http://localhost:27890/callback?code=4%2F0Ab+c&state=s1"))
    assertEquals(want, Redirect.parse("  ?code=4%2F0Ab+c&state=s1#frag "))
    assertEquals(want, Redirect.parse("code=4%2F0Ab+c&state=s1"))
    assertEquals(Redirect(null, "s1", "access_denied", null), Redirect.parse("http://127.0.0.1:1/callback?error=access_denied&state=s1"))
    assertNull("no state", Redirect.parse("http://127.0.0.1:1/callback?code=c"))
    assertNull("no code", Redirect.parse("https://example.com/"))
  }

  @Test
  fun aSignInPageSaysWhereItComesBack() {
    val s = SignInStart("id", "https://accounts.example/o/oauth2/auth?client_id=x&redirect_uri=http%3A%2F%2F127.0.0.1%3A27890%2Fcallback&state=abc")
    assertEquals("http://127.0.0.1:27890/callback", s.redirectUri)
    assertEquals("abc", s.state)
    assertEquals(27890, SignInStart.loopbackPort(s.redirectUri))
    assertEquals(27891, SignInStart.loopbackPort("http://localhost:27891/callback"))
    assertNull("not this phone", SignInStart.loopbackPort("https://hermes.example/callback"))
    assertNull("a privileged port", SignInStart.loopbackPort("http://127.0.0.1:80/callback"))
  }

  @Test
  fun theCatcherHearsTheBrowserComeBack() = runBlocking {
    val catcher = LoopbackCatcher.open()
    val got = async(Dispatchers.IO) { catcher.await() }
    delay(100)
    fun get(path: String): Pair<Int, String> {
      val c = URL("http://127.0.0.1:${catcher.port}$path").openConnection() as HttpURLConnection
      return c.responseCode to (runCatching { c.inputStream } .getOrElse { c.errorStream }).bufferedReader().readText()
    }
    // Something else knocking first doesn't end it.
    val (other, _) = withContext(Dispatchers.IO) { get("/favicon.ico") }
    assertEquals(404, other)
    val (status, page) = withContext(Dispatchers.IO) { get("/callback?code=abc&state=s1") }
    assertEquals(200, status)
    assertTrue(page.contains("go back to Hermes"))
    assertEquals(Redirect("abc", "s1", null, null), withTimeout(5_000) { got.await() })
    assertEquals("http://127.0.0.1:${catcher.port}/callback", catcher.redirectUri)
  }
}
