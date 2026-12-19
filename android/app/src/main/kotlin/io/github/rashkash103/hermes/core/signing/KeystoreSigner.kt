package io.github.rashkash103.hermes.core.signing

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * Keys live in the Android Keystore and never leave it. The approval key requires a
 * strong biometric for every use, so it can only sign inside a BiometricPrompt
 * (see [approvalSignature]).
 */
class KeystoreSigner : RequestSigner {
  private val keyStore: KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

  override fun ensureKeys() {
    if (!keyStore.containsAlias(APPROVAL_ALIAS)) {
      try {
        generate(APPROVAL_ALIAS, userAuth = true)
      } catch (e: Exception) {
        // No strong biometric enrolled: an IllegalStateException, which Android 17 wraps in
        // another exception.
        if (generateSequence<Throwable>(e) { it.cause }.any { it is IllegalStateException }) throw BiometricRequiredException(e)
        throw e
      }
    }
    if (!keyStore.containsAlias(DEVICE_ALIAS)) generate(DEVICE_ALIAS, userAuth = false)
  }

  override fun deleteKeys() {
    listOf(DEVICE_ALIAS, APPROVAL_ALIAS).forEach { if (keyStore.containsAlias(it)) keyStore.deleteEntry(it) }
  }

  override fun publicKey(kind: KeyKind): ByteArray =
    keyStore.getCertificate(alias(kind))?.publicKey?.encoded
      ?: error("No ${kind.header} key; pair first")

  override fun sign(kind: KeyKind, data: ByteArray): ByteArray {
    check(kind == KeyKind.Device) { "The approval key signs only through approvalSignature()" }
    return Signature.getInstance(ALGORITHM).run {
      initSign(privateKey(kind))
      update(data)
      sign()
    }
  }

  /**
   * An initialized signature for the approval key. Pass it to BiometricPrompt as a
   * CryptoObject; after authentication succeeds, sign with it once.
   */
  fun approvalSignature(): Signature =
    Signature.getInstance(ALGORITHM).apply { initSign(privateKey(KeyKind.Approval)) }

  private fun privateKey(kind: KeyKind): PrivateKey =
    keyStore.getKey(alias(kind), null) as? PrivateKey ?: error("No ${kind.header} key; pair first")

  private fun alias(kind: KeyKind) = when (kind) {
    KeyKind.Device -> DEVICE_ALIAS
    KeyKind.Approval -> APPROVAL_ALIAS
  }

  private fun generate(alias: String, userAuth: Boolean) {
    val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
      .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
      .setDigests(KeyProperties.DIGEST_SHA256)
      .apply {
        if (userAuth) {
          setUserAuthenticationRequired(true)
          setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
          setInvalidatedByBiometricEnrollment(true)
        }
      }
      .build()
    KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE).run {
      initialize(spec)
      generateKeyPair()
    }
  }

  companion object {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val ALGORITHM = "SHA256withECDSA"
    private const val DEVICE_ALIAS = "hermes.device"
    private const val APPROVAL_ALIAS = "hermes.approval"
  }
}
