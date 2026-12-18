package io.github.rashkash103.hermes.core.bridge

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.core.signing.KeyKind
import io.github.rashkash103.hermes.core.signing.RequestAuthenticator
import io.github.rashkash103.hermes.core.signing.SigningScheme
import io.github.rashkash103.hermes.core.signing.SoftwareSigner
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class BridgeApiTest {
  private val server = MockWebServer()
  private val signer = SoftwareSigner()
  private val api = BridgeApi(OkHttpClient(), signer, RequestAuthenticator(signer))
  private lateinit var base: String

  @Before
  fun start() {
    server.start()
    base = server.url("/").toString().trimEnd('/')
  }

  @After
  fun stop() = server.close()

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
}
