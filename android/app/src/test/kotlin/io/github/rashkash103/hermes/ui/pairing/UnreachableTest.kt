package io.github.rashkash103.hermes.ui.pairing

import java.io.IOException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnreachableTest {
  @Test
  fun aMissingClientCertificatePointsAtTheSetting() {
    val e = SSLException("Read error: ssl=0x7e: error:1000045c:SSL routines:OPENSSL_internal:TLSV1_ALERT_CERTIFICATE_REQUIRED")
    assertTrue(unreachable(e).contains("Choose one under Client certificate"))
  }

  @Test
  fun anUntrustedServerSaysSo() {
    val e = SSLHandshakeException("java.security.cert.CertPathValidatorException: Trust anchor for certification path not found.")
    assertTrue(unreachable(e).contains("isn't trusted"))
  }

  @Test
  fun otherFailuresKeepTheirMessage() {
    assertEquals("Couldn't reach the bridge: timeout", unreachable(IOException("timeout")))
  }
}
