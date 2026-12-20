package io.github.rashkash103.hermes.core.bridge

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ClientCertificateTest {
  private fun certificate() = ClientCertificate(ApplicationProvider.getApplicationContext())

  @Test
  fun offersNothingUntilOneIsChosen() {
    val km = certificate().keyManager
    assertNull(km.chooseClientAlias(arrayOf("EC"), null, null))
    assertNull(km.chooseEngineClientAlias(arrayOf("EC"), null, null))
    assertNull(km.getClientAliases("EC", null))
    assertNull(km.getPrivateKey("anything"))
    assertNull(km.getCertificateChain("anything"))
  }

  @Test
  fun neverActsAsAServer() {
    val km = certificate().keyManager
    assertNull(km.getServerAliases("EC", null))
    assertNull(km.chooseServerAlias("EC", null, null))
  }

  @Test
  fun theChoiceIsKeptAndCanBeDropped() {
    certificate().choose("my-phone")
    val again = certificate()
    assertEquals("my-phone", again.alias.value)
    again.choose(null)
    assertNull(certificate().alias.value)
  }

  @Test
  fun aChosenAliasTheStoreCantGiveIsNotOffered() {
    // The credential store has no such key (or no grant): no certificate rather than a broken one.
    val cert = certificate()
    cert.choose("missing")
    assertNull(cert.keyManager.chooseClientAlias(arrayOf("EC"), null, null))
  }

  @Test
  fun buildsASocketFactoryOnThePlatformTrust() {
    val trust = ClientCertificate.systemTrust()
    assertNotNull(ClientCertificate.socketFactory(certificate().keyManager, trust))
  }
}
