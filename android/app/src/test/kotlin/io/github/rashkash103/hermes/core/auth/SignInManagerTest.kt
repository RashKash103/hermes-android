package io.github.rashkash103.hermes.core.auth

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import io.github.rashkash103.hermes.data.SettingsStore
import java.io.IOException
import java.nio.file.Files
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import kotlin.io.encoding.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** AES-GCM with an in-memory key, standing in for the Keystore. */
class FakeSecretBox : SecretBox {
  private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
  var destroyed = false

  override fun seal(plain: ByteArray): ByteArray {
    val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
    return c.iv + c.doFinal(plain)
  }

  override fun open(sealed: ByteArray): ByteArray {
    val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, 12)) }
    return c.doFinal(sealed, 12, sealed.size - 12)
  }

  override fun destroy() {
    destroyed = true
  }
}

class SignInManagerTest {
  private val server = MockWebServer()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val dir = Files.createTempDirectory("signin").toFile()
  private val settings = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { dir.resolve("s.preferences_pb") })
  private val box = FakeSecretBox()
  private var now = 1_000_000_000_000L
  private lateinit var method: AuthMethod.Oidc

  private fun manager() = SignInManager(settings, box, OidcClient(OkHttpClient(), now = { now }), now = { now })

  @Before
  fun start() {
    server.start()
    method = AuthMethod.Oidc(server.url("/").toString().replace("127.0.0.1", "localhost").trimEnd('/'), "app", bearer = "access_token")
  }

  @After
  fun stop() {
    server.close()
    scope.cancel()
    dir.deleteRecursively()
  }

  private fun oidcCredential(expiresAt: Long) =
    Credential.Oidc(method.issuer + "/token", "at1", refreshToken = "rt1", expiresAt = expiresAt, bearer = "access_token")

  @Test
  fun noSignInMeansNoHeader() = runBlocking {
    assertNull(manager().header())
  }

  @Test
  fun storesTheCredentialSealedAndReloadsIt() = runBlocking {
    manager().save(AuthMethod.Token, Credential.Token("t0ken-value"))
    val stored = settings.sealedCredential()!!
    assertFalse("t0ken-value" in stored)
    assertTrue("t0ken-value" in box.open(Base64.decode(stored)).decodeToString())
    // A new manager, as after a restart, reads it back.
    assertEquals("Bearer t0ken-value", manager().header())
  }

  @Test
  fun refreshesShortlyBeforeExpiry() = runBlocking {
    val m = manager()
    m.save(method, oidcCredential(expiresAt = now + 10 * 60_000))
    assertEquals("Bearer at1", m.header())
    assertEquals(0, server.requestCount)

    now += 9 * 60_000 + 30_000 // 30 s left: inside the refresh margin
    server.enqueue(MockResponse.Builder().body("""{"access_token":"at2","expires_in":600}""").build())
    assertEquals("Bearer at2", m.header())
    // The renewed token is saved, with the refresh token kept.
    assertEquals("Bearer at2", manager().header())
    assertTrue(server.takeRequest().body!!.utf8().contains("refresh_token=rt1"))
  }

  @Test
  fun aRefusedRefreshAsksForSignIn() = runBlocking {
    val m = manager()
    m.save(method, oidcCredential(expiresAt = now - 1))
    server.enqueue(MockResponse.Builder().code(400).body("""{"error":"invalid_grant"}""").build())
    try {
      m.header()
      fail()
    } catch (_: SignInRequiredException) {
    }
    assertTrue(m.needsSignIn.value)
    // Signing in again clears it.
    m.save(method, oidcCredential(expiresAt = now + 3_600_000))
    assertFalse(m.needsSignIn.value)
  }

  @Test
  fun anUnreachableProviderIsNotARefusal() = runBlocking {
    val m = manager()
    m.save(method, oidcCredential(expiresAt = now - 1))
    server.enqueue(MockResponse.Builder().code(502).body("bad gateway").build())
    try {
      m.header()
      fail()
    } catch (e: IOException) {
      assertFalse(e is SignInRequiredException)
    }
    assertFalse(m.needsSignIn.value)
  }

  @Test
  fun rejectionRenewsOidcButNotTokens() = runBlocking {
    val m = manager()
    m.save(method, oidcCredential(expiresAt = now + 3_600_000))
    server.enqueue(MockResponse.Builder().body("""{"access_token":"at2","expires_in":600}""").build())
    assertTrue(m.rejected())
    assertEquals("Bearer at2", m.header())

    m.save(AuthMethod.Token, Credential.Token("t"))
    assertFalse(m.rejected())
    assertTrue(m.needsSignIn.value)
  }

  @Test
  fun aMissingCredentialNeedsSignIn() = runBlocking {
    settings.saveSignIn(AuthMethod.Basic.toJson().toString(), null)
    val m = manager()
    try {
      m.header()
      fail()
    } catch (_: SignInRequiredException) {
    }
    assertTrue(m.needsSignIn.value)
  }

  @Test
  fun forgetDestroysTheKey() = runBlocking {
    val m = manager()
    m.save(AuthMethod.Token, Credential.Token("t"))
    m.forget()
    assertTrue(box.destroyed)
    assertNull(m.header())
  }
}
