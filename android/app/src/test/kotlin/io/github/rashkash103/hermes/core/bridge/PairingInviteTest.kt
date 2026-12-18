package io.github.rashkash103.hermes.core.bridge

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.rashkash103.hermes.core.auth.AuthMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PairingInviteTest {
  @Test
  fun parsesBridgeQrUri() {
    val invite = PairingInvite.parse("hermesbridge://pair?v=1&url=https%3A%2F%2Fhermes.example.ts.net%2F&code=abcde-fghij")
    assertEquals(PairingInvite("https://hermes.example.ts.net", "ABCDE-FGHIJ"), invite)
  }

  @Test
  fun carriesTheSignInMethod() {
    val invite = PairingInvite.parse(
      "hermesbridge://pair?v=1&url=https%3A%2F%2Fbridge.example&code=X&auth=oidc" +
        "&issuer=https%3A%2F%2Fauth.example%2Fapplication%2Fo%2Fhermes%2F&client_id=app&scopes=openid+offline_access&bearer=id_token",
    )!!
    assertEquals(AuthMethod.Oidc("https://auth.example/application/o/hermes", "app", listOf("openid", "offline_access")), invite.auth)
    assertEquals(AuthMethod.Token, PairingInvite.parse("hermesbridge://pair?v=1&url=https%3A%2F%2Fb.example&code=X&auth=token")!!.auth)
    assertNull(PairingInvite.parse("hermesbridge://pair?v=1&url=https%3A%2F%2Fb.example&code=X")!!.auth)
  }

  @Test
  fun trimsWhitespace() {
    assertEquals(
      "https://b.example",
      PairingInvite.parse("  hermesbridge://pair?v=1&url=https%3A%2F%2Fb.example&code=X  ")?.bridgeUrl,
    )
  }

  @Test
  fun rejectsOtherLinks() {
    listOf(
      "https://hermes.example/pair?v=1&url=https%3A%2F%2Fa&code=X",
      "hermesbridge://other?v=1&url=https%3A%2F%2Fa.example&code=X",
      "hermesbridge://pair?v=2&url=https%3A%2F%2Fa.example&code=X",
      "hermesbridge://pair?v=1&code=X",
      "hermesbridge://pair?v=1&url=https%3A%2F%2Fa.example",
      "hermesbridge://pair?v=1&url=https%3A%2F%2Fa.example&code=",
      // Cleartext is allowed only for local development addresses.
      "hermesbridge://pair?v=1&url=http%3A%2F%2Fevil.example&code=X",
      "hermesbridge://pair?v=1&url=javascript%3Aalert(1)&code=X",
      "not a link",
      "",
    ).forEach { assertNull(it, PairingInvite.parse(it)) }
  }

  @Test
  fun bridgeUrls() {
    assertTrue(PairingInvite.isBridgeUrl("https://hermes.tail1234.ts.net"))
    assertTrue(PairingInvite.isBridgeUrl("https://10.0.0.5:8443"))
    assertTrue(PairingInvite.isBridgeUrl("http://10.0.2.2:18080"))
    assertTrue(PairingInvite.isBridgeUrl("http://localhost:8080"))
    assertFalse(PairingInvite.isBridgeUrl("http://hermes.example"))
    assertFalse(PairingInvite.isBridgeUrl("https://"))
    assertFalse(PairingInvite.isBridgeUrl("ftp://hermes.example"))
    assertFalse(PairingInvite.isBridgeUrl("hermes.example"))
  }
}
