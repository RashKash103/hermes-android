package io.github.rashkash103.hermes.core.signing

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Which of the device's two Keystore keys signs a request. See contract/bridge-api.yaml. */
enum class KeyKind(val header: String) {
  /** Signs every request and the WebSocket upgrade. No user authentication. */
  Device("device"),

  /** Requires a biometric for each use. Signs approval answers only. */
  Approval("approval"),
}

/** The request-signing scheme shared with the bridge (contract/bridge-api.yaml, "Request signing"). */
object SigningScheme {
  const val HEADER_DEVICE = "Hermes-Device"
  const val HEADER_KEY = "Hermes-Key"
  const val HEADER_TIMESTAMP = "Hermes-Timestamp"
  const val HEADER_NONCE = "Hermes-Nonce"
  const val HEADER_SIGNATURE = "Hermes-Signature"

  private val b64 = Base64.getUrlEncoder().withoutPadding()
  private val random = SecureRandom()

  fun stringToSign(
    method: String,
    pathAndQuery: String,
    timestamp: String,
    nonce: String,
    body: ByteArray,
  ): String = listOf(
    "hermes-v1",
    method.uppercase(),
    pathAndQuery,
    timestamp,
    nonce,
    sha256Hex(body),
  ).joinToString("\n")

  fun newNonce(): String = ByteArray(16).also(random::nextBytes).let(b64::encodeToString)

  fun encode(bytes: ByteArray): String = b64.encodeToString(bytes)

  fun decode(text: String): ByteArray = Base64.getUrlDecoder().decode(text)

  private fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

/** Produces ECDSA-SHA256 signatures with the device's keys. */
interface RequestSigner {
  /** X.509 SubjectPublicKeyInfo DER of the key. */
  fun publicKey(kind: KeyKind): ByteArray

  /** ASN.1 DER ECDSA-SHA256 signature of [data]. */
  fun sign(kind: KeyKind, data: ByteArray): ByteArray

  /** Creates both keys if they do not exist yet. */
  fun ensureKeys()

  /** Deletes both keys, on unpair. */
  fun deleteKeys()
}

/** Signs HTTP requests for the bridge. */
class RequestAuthenticator(
  private val signer: RequestSigner,
  private val clock: () -> Long = { System.currentTimeMillis() / 1000 },
  private val nonces: () -> String = SigningScheme::newNonce,
) {
  /** Returns the signature headers for a request made by [deviceId]. */
  fun headers(
    deviceId: String,
    method: String,
    pathAndQuery: String,
    body: ByteArray,
    kind: KeyKind = KeyKind.Device,
  ): Map<String, String> = signedBy(deviceId, method, pathAndQuery, body, kind) { signer.sign(kind, it) }

  /**
   * Headers signed with the approval key, through [sign]: a Keystore signature the user unlocked
   * with biometrics, good for this one request.
   */
  fun approvalHeaders(
    deviceId: String,
    method: String,
    pathAndQuery: String,
    body: ByteArray,
    sign: (ByteArray) -> ByteArray,
  ): Map<String, String> = signedBy(deviceId, method, pathAndQuery, body, KeyKind.Approval, sign)

  private fun signedBy(
    deviceId: String,
    method: String,
    pathAndQuery: String,
    body: ByteArray,
    kind: KeyKind,
    sign: (ByteArray) -> ByteArray,
  ): Map<String, String> {
    val timestamp = clock().toString()
    val nonce = nonces()
    val toSign = SigningScheme.stringToSign(method, pathAndQuery, timestamp, nonce, body)
    val signature = sign(toSign.toByteArray(Charsets.UTF_8))
    return mapOf(
      SigningScheme.HEADER_DEVICE to deviceId,
      SigningScheme.HEADER_KEY to kind.header,
      SigningScheme.HEADER_TIMESTAMP to timestamp,
      SigningScheme.HEADER_NONCE to nonce,
      SigningScheme.HEADER_SIGNATURE to SigningScheme.encode(signature),
    )
  }
}

/** Pairing needs a strong biometric enrolled: approvals are signed with it. */
class BiometricRequiredException(cause: Throwable? = null) :
  IllegalStateException("Biometric unlock must be set up", cause)
