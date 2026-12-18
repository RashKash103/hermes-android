package io.github.rashkash103.hermes.core.signing

import io.github.rashkash103.hermes.Contract
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SigningSchemeTest {
  @Serializable
  data class Vector(
    val name: String,
    @SerialName("public_key") val publicKey: String,
    @SerialName("private_key_pkcs8") val privateKey: String,
    val method: String,
    @SerialName("path_and_query") val pathAndQuery: String,
    val timestamp: String,
    val nonce: String,
    val body: String,
    @SerialName("string_to_sign") val stringToSign: String,
    val signature: String,
  )

  private val vectors: List<Vector> =
    Json.decodeFromString(Contract.file("examples/signing/vectors.json").readText())

  @Test
  fun stringToSignMatchesBridgeVectors() {
    assertTrue(vectors.size >= 3)
    for (v in vectors) {
      assertEquals(
        v.name,
        v.stringToSign,
        SigningScheme.stringToSign(v.method, v.pathAndQuery, v.timestamp, v.nonce, v.body.toByteArray()),
      )
    }
  }

  @Test
  fun bridgeSignaturesVerifyWithJca() {
    for (v in vectors) {
      val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(SigningScheme.decode(v.publicKey)))
      val ok = Signature.getInstance("SHA256withECDSA").run {
        initVerify(pub)
        update(v.stringToSign.toByteArray())
        verify(SigningScheme.decode(v.signature))
      }
      assertTrue(v.name, ok)
    }
  }

  @Test
  fun jcaSignaturesHaveTheEncodingTheBridgeExpects() {
    // Sign with the vector's private key the way the Keystore does, then check the
    // signature verifies against the published key: DER, base64url without padding.
    val v = vectors.first()
    val priv = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(SigningScheme.decode(v.privateKey)))
    val sig = Signature.getInstance("SHA256withECDSA").run {
      initSign(priv)
      update(v.stringToSign.toByteArray())
      sign()
    }
    val encoded = SigningScheme.encode(sig)
    assertTrue("no padding", !encoded.contains('='))
    assertTrue("url-safe", !encoded.contains('+') && !encoded.contains('/'))
    val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(SigningScheme.decode(v.publicKey)))
    assertTrue(Signature.getInstance("SHA256withECDSA").run {
      initVerify(pub)
      update(v.stringToSign.toByteArray())
      verify(SigningScheme.decode(encoded))
    })
  }

  @Test
  fun nonceIs16RandomBytes() {
    val a = SigningScheme.newNonce()
    val b = SigningScheme.newNonce()
    assertEquals(16, SigningScheme.decode(a).size)
    assertTrue(a != b)
  }

  @Test
  fun authenticatorProducesVerifiableHeaders() {
    val signer = SoftwareSigner().apply { ensureKeys() }
    val auth = RequestAuthenticator(signer, clock = { 1_766_059_200 }, nonces = { "bm9uY2Vub25jZW5vbmNlMTI" })
    val body = """{"transport":"none"}""".toByteArray()
    val h = auth.headers("dev_1", "put", "/v1/devices/dev_1/push", body)
    assertEquals("dev_1", h[SigningScheme.HEADER_DEVICE])
    assertEquals("device", h[SigningScheme.HEADER_KEY])
    assertEquals("1766059200", h[SigningScheme.HEADER_TIMESTAMP])
    val expected = SigningScheme.stringToSign("PUT", "/v1/devices/dev_1/push", "1766059200", "bm9uY2Vub25jZW5vbmNlMTI", body)
    assertTrue(signer.verify(KeyKind.Device, expected.toByteArray(), SigningScheme.decode(h.getValue(SigningScheme.HEADER_SIGNATURE))))
  }
}
