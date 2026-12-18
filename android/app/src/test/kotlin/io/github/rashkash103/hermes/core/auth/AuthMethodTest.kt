package io.github.rashkash103.hermes.core.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AuthMethodTest {
  @Test
  fun fromInvite() {
    assertNull(AuthMethod.fromInvite(mapOf("v" to "1")))
    assertEquals(AuthMethod.Token, AuthMethod.fromInvite(mapOf("auth" to "token")))
    assertEquals(AuthMethod.Basic, AuthMethod.fromInvite(mapOf("auth" to "basic")))
    assertEquals(
      AuthMethod.Oidc("https://auth.example/application/o/hermes", "app", listOf("openid", "offline_access"), "access_token"),
      AuthMethod.fromInvite(
        mapOf(
          "auth" to "oidc", "issuer" to "https://auth.example/application/o/hermes/", "client_id" to "app",
          "scopes" to "openid offline_access", "bearer" to "access_token",
        ),
      ),
    )
    // An OIDC code without a usable issuer is not a method.
    assertNull(AuthMethod.fromInvite(mapOf("auth" to "oidc", "issuer" to "http://auth.example", "client_id" to "app")))
    assertNull(AuthMethod.fromInvite(mapOf("auth" to "saml")))
  }

  @Test
  fun jsonRoundTripsAndMatchesTheBridge() {
    // As the bridge's GET /v1/auth writes it (internal/userauth Method).
    val bridge = """{"type":"oidc","issuer":"https://auth.example/o","client_id":"app","scopes":["openid","profile","offline_access"],"bearer":"id_token"}"""
    val method = AuthMethod.fromJson(bridge)!!
    assertEquals(AuthMethod.Oidc("https://auth.example/o", "app"), method)
    assertEquals(method, AuthMethod.fromJson(method.toJson().toString()))
    assertEquals(AuthMethod.None, AuthMethod.fromJson("""{"type":"none"}"""))
    assertNull(AuthMethod.fromJson("<html>login</html>"))
  }

  @Test
  fun openidScopeIsAlwaysAsked() {
    assertEquals(listOf("openid", "email"), AuthMethod.oidc("https://a.example", "c", listOf("email"), null)!!.scopes)
  }

  @Test
  fun credentialsDoNotPrintSecrets() {
    val text = listOf(Credential.Token("s3cret"), Credential.Basic("me", "s3cret"), Credential.Oidc("https://t", "s3cret", "s3cret", "s3cret"))
      .joinToString()
    assert("s3cret" !in text) { text }
    assertEquals("Basic bWU6cHc=", Credential.Basic("me", "pw").header())
  }
}
