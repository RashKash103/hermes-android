package io.github.rashkash103.hermes.core.signing

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** An in-memory [RequestSigner] for tests. */
class SoftwareSigner : RequestSigner {
  private var keys: Map<KeyKind, KeyPair> = emptyMap()

  override fun ensureKeys() {
    if (keys.isNotEmpty()) return
    keys = KeyKind.entries.associateWith {
      KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
      }
    }
  }

  override fun deleteKeys() {
    keys = emptyMap()
  }

  override fun publicKey(kind: KeyKind): ByteArray = keys.getValue(kind).public.encoded

  override fun sign(kind: KeyKind, data: ByteArray): ByteArray =
    Signature.getInstance("SHA256withECDSA").run {
      initSign(keys.getValue(kind).private)
      update(data)
      sign()
    }

  fun verify(kind: KeyKind, data: ByteArray, signature: ByteArray): Boolean =
    Signature.getInstance("SHA256withECDSA").run {
      initVerify(keys.getValue(kind).public)
      update(data)
      verify(signature)
    }
}
