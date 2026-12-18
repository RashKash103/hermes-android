package io.github.rashkash103.hermes.core.auth

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts small secrets for storage. */
interface SecretBox {
  fun seal(plain: ByteArray): ByteArray

  fun open(sealed: ByteArray): ByteArray

  /** Deletes the key, making everything sealed with it unreadable. */
  fun destroy()
}

/** AES-256-GCM with a key that never leaves the Android Keystore. Output: 12-byte IV then ciphertext. */
class KeystoreSecretBox(private val alias: String = "hermes.signin") : SecretBox {
  private val keyStore: KeyStore by lazy { KeyStore.getInstance(PROVIDER).apply { load(null) } }

  private fun key(): SecretKey {
    (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
    generator.init(
      KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build(),
    )
    return generator.generateKey()
  }

  override fun seal(plain: ByteArray): ByteArray {
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.ENCRYPT_MODE, key())
    return ByteBuffer.allocate(cipher.iv.size + plain.size + 16).put(cipher.iv).put(cipher.doFinal(plain)).array()
  }

  override fun open(sealed: ByteArray): ByteArray {
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, IV_SIZE))
    return cipher.doFinal(sealed, IV_SIZE, sealed.size - IV_SIZE)
  }

  override fun destroy() {
    if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
  }

  private companion object {
    const val PROVIDER = "AndroidKeyStore"
    const val TRANSFORMATION = "AES/GCM/NoPadding"
    const val IV_SIZE = 12
  }
}
