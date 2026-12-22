package io.github.rashkash103.hermes.core.bridge

import io.github.rashkash103.hermes.core.auth.AuthMethod
import io.github.rashkash103.hermes.core.auth.FakeAuth
import io.github.rashkash103.hermes.core.auth.SignInRequiredException
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.core.signing.KeyKind
import io.github.rashkash103.hermes.core.signing.RequestAuthenticator
import io.github.rashkash103.hermes.core.signing.SigningScheme
import io.github.rashkash103.hermes.core.signing.SoftwareSigner
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class BridgeApiTest {
  private val server = MockWebServer()
  private val signer = SoftwareSigner()
  private val api = BridgeApi(OkHttpClient(), signer, RequestAuthenticator(signer), FakeAuth())

  private fun apiWith(auth: FakeAuth) = BridgeApi(OkHttpClient(), signer, RequestAuthenticator(signer), auth)
  private lateinit var base: String

  @Before
  fun start() {
    server.start()
    base = server.url("/").toString().trimEnd('/')
  }

  @After
  fun stop() = server.close()

  @Test
  fun codeCheckAsksBeforeSignInAndToleratesOthersAnswering() = runTest {
    val invite = PairingInvite(base, "ABCDE-FGHIJ")
    server.enqueue(MockResponse.Builder().code(200).body("""{"valid":false}""").build())
    assertEquals(false, api.codeLive(invite))
    val request = server.takeRequest()
    assertEquals("/v1/pairing-codes/check", request.url.encodedPath)
    assertEquals(null, request.headers["Authorization"])
    assertEquals("ABCDE-FGHIJ", GatewayJson.parseToJsonElement(request.body!!.utf8()).jsonObject.string("code"))
    server.enqueue(MockResponse.Builder().code(200).body("""{"valid":true}""").build())
    assertEquals(true, api.codeLive(invite))
    // An older bridge, or a proxy's login page: no answer, so pairing goes on as before.
    server.enqueue(MockResponse.Builder().code(404).body("not found").build())
    assertEquals(null, api.codeLive(invite))
    server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "https://login.example/").build())
    assertEquals(null, api.codeLive(invite))
  }

  @Test
  fun pairSendsBothPublicKeys() = runTest {
    server.enqueue(MockResponse.Builder().code(201).body("""{"device_id":"dev_abc"}""").build())
    val id = api.pair(PairingInvite(base, "ABCDE-FGHIJ"), "Pixel 10")
    assertEquals("dev_abc", id)

    val request = server.takeRequest()
    assertEquals("POST", request.method)
    assertEquals("/v1/pair", request.url.encodedPath)
    val body = GatewayJson.parseToJsonElement(request.body!!.utf8()).jsonObject
    assertEquals("ABCDE-FGHIJ", body.string("code"))
    assertEquals("Pixel 10", body.string("name"))
    val device = body.string("device_key")!!
    val approval = body.string("approval_key")!!
    assertNotEquals(device, approval)
    // Keys are base64url SPKI, which the bridge parses with x509.ParsePKIXPublicKey.
    listOf(device, approval).forEach {
      KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(SigningScheme.decode(it)))
    }
    assertTrue(signer.publicKey(KeyKind.Device).contentEquals(SigningScheme.decode(device)))
  }

  @Test
  fun refreshingAnArtifactFallsBackToTheKeptCopyOnAnOlderBridge() = runTest {
    signer.ensureKeys()
    val creds = BridgeCredentials(base, "dev_abc")
    val body = """{"id":"air","title":"Air","kind":"dashboard","content":"{}","version":2,"updated_at":1.0,"refreshed_at":5.5,"problem":"no key"}"""
    server.enqueue(MockResponse.Builder().body(body).build())
    val a = api.refreshArtifact(creds, "air", force = true)!!
    assertEquals(5.5, a.refreshedAt!!, 0.0)
    assertEquals("no key", a.problem)
    val sent = server.takeRequest()
    assertEquals("POST /v1/artifacts/air/refresh", "${sent.method} ${sent.url.encodedPath}")
    assertEquals("""{"force":true}""", sent.body!!.utf8())

    server.enqueue(MockResponse.Builder().code(404).body("404 page not found").build())
    server.enqueue(MockResponse.Builder().body("""{"id":"air","title":"Air","kind":"dashboard","content":"{}","version":1}""").build())
    assertEquals(1, api.refreshArtifact(creds, "air", force = false)!!.version)
    server.takeRequest()
    assertEquals("GET", server.takeRequest().method)

    // Neither has it: gone.
    repeat(2) { server.enqueue(MockResponse.Builder().code(404).body("""{"error":"not_found"}""").build()) }
    assertNull(api.refreshArtifact(creds, "air", force = false))
  }

  @Test
  fun pairErrorsCarryTheBridgeCode() = runTest {
    server.enqueue(
      MockResponse.Builder().code(403)
        .body("""{"error":"invalid_code","message":"pairing code is unknown, expired or already used"}""").build(),
    )
    try {
      api.pair(PairingInvite(base, "WRONG"), "Pixel")
      fail("expected BridgeException")
    } catch (e: BridgeException) {
      assertEquals(403, e.status)
      assertEquals("invalid_code", e.error)
    }
  }

  @Test
  fun nonJsonErrorsStillFail() = runTest {
    server.enqueue(MockResponse.Builder().code(502).body("<html>bad gateway</html>").build())
    try {
      api.pair(PairingInvite(base, "X"), "Pixel")
      fail("expected BridgeException")
    } catch (e: BridgeException) {
      assertEquals("http_502", e.error)
    }
  }

  @Test
  fun signedRequestsVerify() = runTest {
    signer.ensureKeys()
    server.enqueue(MockResponse.Builder().code(204).build())
    api.setForeground(BridgeCredentials(base, "dev_abc"), "sess_1")

    val request = server.takeRequest()
    assertEquals("PUT", request.method)
    val headers = request.headers
    assertEquals("dev_abc", headers[SigningScheme.HEADER_DEVICE])
    assertEquals("device", headers[SigningScheme.HEADER_KEY])
    val body = request.body!!.toByteArray()
    assertEquals("""{"session_id":"sess_1"}""", String(body))
    val toSign = SigningScheme.stringToSign(
      "PUT",
      "/v1/devices/self/foreground",
      headers[SigningScheme.HEADER_TIMESTAMP]!!,
      headers[SigningScheme.HEADER_NONCE]!!,
      body,
    )
    assertTrue(
      signer.verify(KeyKind.Device, toSign.toByteArray(), SigningScheme.decode(headers[SigningScheme.HEADER_SIGNATURE]!!)),
    )
  }

  @Test
  fun sendsTheSignInAndRenewsItOnce() = runTest {
    signer.ensureKeys()
    val auth = FakeAuth(listOf("Bearer old", "Bearer new"), renews = true)
    server.enqueue(MockResponse.Builder().code(401).body("""{"error":"sign_in_rejected"}""").build())
    server.enqueue(MockResponse.Builder().code(204).build())
    apiWith(auth).setForeground(BridgeCredentials(base, "dev_abc"), null)

    val first = server.takeRequest()
    val second = server.takeRequest()
    assertEquals("Bearer old", first.headers["Authorization"])
    assertEquals("Bearer new", second.headers["Authorization"])
    // Re-signed: the bridge would refuse a reused nonce.
    assertNotEquals(first.headers[SigningScheme.HEADER_NONCE], second.headers[SigningScheme.HEADER_NONCE])
    assertEquals(1, auth.rejections.get())
  }

  @Test
  fun aSecondRefusalNeedsTheUser() = runTest {
    signer.ensureKeys()
    val auth = FakeAuth(listOf("Bearer a", "Bearer b"), renews = true)
    repeat(2) { server.enqueue(MockResponse.Builder().code(401).body("""{"error":"sign_in_rejected"}""").build()) }
    try {
      apiWith(auth).setForeground(BridgeCredentials(base, "dev_abc"), null)
      fail()
    } catch (_: SignInRequiredException) {
    }
    assertTrue(auth.refusedCalled)
  }

  @Test
  fun aProxyLoginRedirectIsARefusedSignIn() = runTest {
    val auth = FakeAuth(listOf("Bearer expired"))
    server.enqueue(MockResponse.Builder().code(302).setHeader("Location", "https://auth.example/login").build())
    try {
      apiWith(auth).pair(PairingInvite(base, "ABCDE-FGHIJ"), "Pixel")
      fail()
    } catch (_: SignInRequiredException) {
    }
    assertEquals(1, server.requestCount)
    assertEquals(1, auth.rejections.get())
  }

  @Test
  fun aRefusedDeviceIsNotASignInProblem() = runTest {
    signer.ensureKeys()
    val auth = FakeAuth(listOf("Bearer ok"), renews = true)
    server.enqueue(MockResponse.Builder().code(401).body("""{"error":"unauthorized","message":"signature does not verify"}""").build())
    try {
      apiWith(auth).setForeground(BridgeCredentials(base, "dev_abc"), null)
      fail()
    } catch (e: BridgeException) {
      assertEquals("unauthorized", e.error)
    }
    assertEquals(0, auth.rejections.get())
  }

  @Test
  fun asksTheBridgeForItsSignIn() = runTest {
    server.enqueue(MockResponse.Builder().body("""{"type":"token"}""").build())
    assertEquals(AuthMethod.Token, api.authMethod(base))
    // Behind forward auth the proxy answers instead.
    server.enqueue(MockResponse.Builder().code(302).setHeader("Location", "https://auth.example/").build())
    assertNull(api.authMethod(base))
    server.enqueue(MockResponse.Builder().code(200).body("<html>sign in</html>").build())
    assertNull(api.authMethod(base))
    assertFalse(server.takeRequest().headers.names().contains("Authorization"))
  }

  @Test
  fun stateWritesReportConflictsWithTheCurrentState() = runTest {
    signer.ensureKeys()
    val creds = BridgeCredentials(base, "dev_abc")
    server.enqueue(MockResponse.Builder().code(200).body("""{"revision":4}""").build())
    server.enqueue(
      MockResponse.Builder().code(409)
        .body("""{"error":"conflict","revision":5,"state":{"settings":{"auto_file":false}}}""").build(),
    )
    val state = kotlinx.serialization.json.buildJsonObject { put("settings", kotlinx.serialization.json.JsonObject(emptyMap())) }
    assertEquals(StateWrite.Saved(4), api.putState(creds, 3, state))
    val sent = GatewayJson.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
    assertEquals("3", sent["revision"].toString())
    val conflict = api.putState(creds, 3, state) as StateWrite.Conflict
    assertEquals(5, conflict.current.revision)
    assertEquals("false", conflict.current.state["settings"]!!.jsonObject["auto_file"].toString())
  }

  @Test
  fun revokeSendsNoBody() = runTest {
    signer.ensureKeys()
    server.enqueue(MockResponse.Builder().code(204).build())
    api.revoke(BridgeCredentials(base, "dev_abc"), "dev_old")
    val request = server.takeRequest()
    assertEquals("DELETE", request.method)
    assertEquals("/v1/devices/dev_old", request.url.encodedPath)
    assertEquals(0L, request.bodySize)
  }

  @Test
  fun devicesAndInvitesParse() = runTest {
    signer.ensureKeys()
    val creds = BridgeCredentials(base, "dev_abc")
    server.enqueue(
      MockResponse.Builder().code(200).body(
        """{"devices":[{"id":"d1","name":"Pixel","created_at":"2026-12-18T12:00:00Z","last_seen_at":null,"push":"none","this_device":true}]}""",
      ).build(),
    )
    server.enqueue(
      MockResponse.Builder().code(201)
        .body("""{"code":"ABCDE-FGHIJ","invite":"hermesbridge://pair?v=1","expires_at":"2026-12-18T12:10:00Z"}""").build(),
    )
    val list = api.devices(creds)
    assertTrue(list.single().thisDevice)
    assertNull(list.single().lastSeenAt)
    assertEquals("ABCDE-FGHIJ", api.invite(creds) { signer.sign(KeyKind.Approval, it) }.code)
    server.takeRequest()
    assertEquals("approval", server.takeRequest().headers[SigningScheme.HEADER_KEY])
  }

  @Test
  fun removingAnotherPhoneIsSignedWithTheApprovalKey() = runTest {
    signer.ensureKeys()
    server.enqueue(MockResponse.Builder().code(204).build())
    api.revokeOther(BridgeCredentials(base, "dev_abc"), "dev_old") { signer.sign(KeyKind.Approval, it) }
    val request = server.takeRequest()
    assertEquals("DELETE", request.method)
    assertEquals("/v1/devices/dev_old", request.url.encodedPath)
    assertEquals(0L, request.bodySize)
    assertEquals("approval", request.headers[SigningScheme.HEADER_KEY])
  }

  @Test
  fun approvalAnswersAreSignedOnceWithTheApprovalKey() = runTest {
    signer.ensureKeys()
    val auth = FakeAuth(listOf("Bearer old", "Bearer new"), renews = true)
    server.enqueue(MockResponse.Builder().code(401).body("""{"error":"sign_in_rejected"}""").build())
    server.enqueue(MockResponse.Builder().code(204).build())
    var signs = 0
    val body = buildJsonObject { put("choice", "once") }
    apiWith(auth).respondApproval(BridgeCredentials(base, "dev_abc"), "req/1", body) {
      signs++
      signer.sign(KeyKind.Approval, it)
    }
    // One fingerprint, one signature: the retry after a renewed sign-in reuses it.
    assertEquals(1, signs)
    server.takeRequest()
    val request = server.takeRequest()
    assertEquals("/v1/requests/req%2F1/respond", request.url.encodedPath)
    val h = request.headers
    assertEquals("approval", h[SigningScheme.HEADER_KEY])
    val toSign = SigningScheme.stringToSign(
      "POST", "/v1/requests/req%2F1/respond", h[SigningScheme.HEADER_TIMESTAMP]!!, h[SigningScheme.HEADER_NONCE]!!, request.body!!.toByteArray(),
    )
    assertTrue(signer.verify(KeyKind.Approval, toSign.toByteArray(), SigningScheme.decode(h[SigningScheme.HEADER_SIGNATURE]!!)))
  }
}

