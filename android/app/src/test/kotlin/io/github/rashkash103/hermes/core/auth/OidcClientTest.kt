package io.github.rashkash103.hermes.core.auth

import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.io.encoding.Base64
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class OidcClientTest {
  private val server = MockWebServer()
  private val now = 1_000_000_000_000L
  private val oidc = OidcClient(OkHttpClient(), SecureRandom(), now = { now })
  private lateinit var issuer: String
  private lateinit var method: AuthMethod.Oidc

  @Before
  fun start() {
    server.start()
    // http is allowed for localhost, which keeps MockWebServer plain.
    issuer = server.url("/application/o/hermes").toString().replace("127.0.0.1", "localhost").trimEnd('/')
    method = AuthMethod.Oidc(issuer, "hermes-android")
  }

  @After
  fun stop() = server.close()

  private fun discovery(iss: String = issuer) = MockResponse.Builder().body(
    """{"issuer":"$iss/","authorization_endpoint":"$issuer/authorize?prompt=login","token_endpoint":"$issuer/token"}""",
  ).build()

  private fun jwt(exp: Long): String {
    val enc = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
    return enc.encode("""{"alg":"ES256"}""".toByteArray()) + "." + enc.encode("""{"sub":"u1","exp":$exp}""".toByteArray()) + ".sig"
  }

  @Test
  fun signsInWithPkce() = runTest {
    server.enqueue(discovery())
    val endpoints = oidc.discover(method)
    val pending = oidc.begin(method, endpoints)
    val query = OidcClient.parseQuery(pending.url)
    assertTrue(pending.url.startsWith("$issuer/authorize?prompt=login&"))
    assertEquals("code", query["response_type"])
    assertEquals("hermes-android", query["client_id"])
    assertEquals(OIDC_REDIRECT_URI, query["redirect_uri"])
    assertEquals("openid profile offline_access", query["scope"])
    assertEquals("S256", query["code_challenge_method"])
    val expected = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
      .encode(MessageDigest.getInstance("SHA-256").digest(pending.codeVerifier.toByteArray()))
    assertEquals(expected, query["code_challenge"])

    server.enqueue(
      MockResponse.Builder().body(
        """{"access_token":"at","id_token":"${jwt(now / 1000 + 300)}","refresh_token":"rt","expires_in":60,"token_type":"Bearer"}""",
      ).build(),
    )
    val cred = oidc.complete(pending, "$OIDC_REDIRECT_URI?code=c0de&state=${pending.state}")
    assertEquals("rt", cred.refreshToken)
    // The ID token is the bearer by default, so its exp sets the expiry, not expires_in.
    assertEquals(now + 300_000, cred.expiresAt)
    assertTrue(cred.header().startsWith("Bearer ey"))

    server.takeRequest() // discovery
    val token = server.takeRequest()
    val form = token.body!!.utf8()
    assertTrue(form, "grant_type=authorization_code" in form && "code=c0de" in form)
    assertTrue(form, "code_verifier=${pending.codeVerifier}" in form && "client_id=hermes-android" in form)
  }

  @Test
  fun refusesForeignOrFailedRedirects() = runTest {
    server.enqueue(discovery())
    val pending = oidc.begin(method, oidc.discover(method))
    for ((redirect, error) in listOf(
      "$OIDC_REDIRECT_URI?code=c&state=forged" to "state_mismatch",
      "$OIDC_REDIRECT_URI?error=access_denied&state=${pending.state}" to "access_denied",
      "$OIDC_REDIRECT_URI?state=${pending.state}" to "no_code",
    )) {
      try {
        oidc.complete(pending, redirect)
        fail(redirect)
      } catch (e: SignInException) {
        assertEquals(error, e.error)
      }
    }
  }

  @Test
  fun discoveryMustNameTheSameIssuer() = runTest {
    server.enqueue(discovery(iss = "https://evil.example"))
    try {
      oidc.discover(method)
      fail()
    } catch (e: SignInException) {
      assertEquals("bad_discovery", e.error)
    }
  }

  @Test
  fun refreshKeepsTheRefreshTokenWhenNotRotated() = runTest {
    val old = Credential.Oidc("$issuer/token", "at", jwt(1), "rt", expiresAt = 1, bearer = "access_token")
    server.enqueue(MockResponse.Builder().body("""{"access_token":"at2","expires_in":120}""").build())
    val fresh = oidc.refresh(method.copy(bearer = "access_token"), old)
    assertEquals("at2", fresh.accessToken)
    assertEquals("rt", fresh.refreshToken)
    assertEquals(now + 120_000, fresh.expiresAt)
    val form = server.takeRequest().body!!.utf8()
    assertTrue(form, "grant_type=refresh_token" in form && "refresh_token=rt" in form)
  }

  @Test
  fun refreshRefusalAndOutageDiffer() = runTest {
    val old = Credential.Oidc("$issuer/token", "at", jwt(1), "rt")
    server.enqueue(MockResponse.Builder().code(400).body("""{"error":"invalid_grant"}""").build())
    try {
      oidc.refresh(method, old)
      fail()
    } catch (e: SignInException) {
      assertEquals("invalid_grant", e.error)
    }
    server.enqueue(MockResponse.Builder().code(503).body("down").build())
    try {
      oidc.refresh(method, old)
      fail()
    } catch (e: IOException) {
      assertNotNull(e.message)
    }
  }
}
