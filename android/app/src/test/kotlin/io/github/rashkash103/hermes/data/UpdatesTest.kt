package io.github.rashkash103.hermes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
  private val release = javaClass.getResource("/updates/release-v0.1.22.json")!!.readText()

  @Test
  fun versionsAreReleasesOnly() {
    assertEquals(Release(0, 1, 22), Release.of("v0.1.22"))
    assertEquals(Release(0, 1, 22), Release.of("0.1.22"))
    assertNull(Release.of("0.1.0-dev"))
    assertNull(Release.of("main-0123abc"))
    assertNull(Release.of("dev"))
    assertTrue(Release(0, 1, 10) > Release(0, 1, 9))
    assertTrue(Release(1, 0, 0) > Release(0, 99, 99))
  }

  @Test
  fun anOlderBridgeLacksWhatCameSince() {
    val b = BridgeFeatures.behind("v0.1.20", "0.1.22")!!
    assertEquals(Release(0, 1, 20), b.bridge)
    assertTrue("Tasker" in b.missing)
    assertTrue("Temporary threads" in b.missing)
    assertTrue("Voice settings" !in b.missing) // came with 0.1.19, which it has
    assertNull(BridgeFeatures.behind("v0.1.22", "0.1.22"))
    assertNull(BridgeFeatures.behind("v0.1.23", "0.1.22")) // newer is fine
    assertNull(BridgeFeatures.behind("main-0123abc", "0.1.22")) // a build of main: can't tell
    assertNull(BridgeFeatures.behind("v0.1.20", "0.1.0-dev")) // a dev app: nothing to say
    assertNull(BridgeFeatures.behind(null, "0.1.22"))
  }

  @Test
  fun aNewerReleaseHasThisFlavorsApkAndItsChecksums() {
    val r = AppRelease.parse(release, current = "0.1.21", flavor = "foss")!!
    assertEquals(Release(0, 1, 22), r.version)
    assertEquals("hermes-0.1.22-foss.apk", r.apk.name)
    assertEquals("SHA256SUMS", r.sums.name)
    assertEquals("https://github.com/RashKash103/hermes-android/releases/tag/v0.1.22", r.page)
    assertEquals("hermes-0.1.22-fcm.apk", AppRelease.parse(release, "0.1.21", "fcm")!!.apk.name)
  }

  @Test
  fun noUpdateUnlessNewerAndWhole() {
    assertNull(AppRelease.parse(release, current = "0.1.22", flavor = "foss"))
    assertNull(AppRelease.parse(release, current = "0.1.23", flavor = "foss"))
    assertNull(AppRelease.parse(release, current = "0.1.0-dev", flavor = "foss"))
    assertNull(AppRelease.parse(release, current = "0.1.21", flavor = "other"))
    assertNull(AppRelease.parse(release.replace("\"prerelease\": false", "\"prerelease\": true"), "0.1.21", "foss"))
    assertNull(AppRelease.parse(release.replace("\"draft\": false", "\"draft\": true"), "0.1.21", "foss"))
    assertNull(AppRelease.parse(release.replace("\"name\": \"SHA256SUMS\"", "\"name\": \"sums.txt\""), "0.1.21", "foss"))
    // A download from anywhere but GitHub is left out, so there's no APK to offer.
    assertNull(AppRelease.parse(release.replace("https://github.com/RashKash103/hermes-android/releases/download/v0.1.22/hermes-0.1.22-foss.apk", "https://example.com/hermes.apk"), "0.1.21", "foss"))
    assertNull(AppRelease.parse("not json", "0.1.21", "foss"))
  }

  @Test
  fun checksumsAreReadByName() {
    val sums = """
      c51679c37dcf14f2a89f6af5a3248a2a8a33a6e4edd1d28a38738707faf46d48  hermes-0.1.22-fcm.apk
      5E263DF91CFA4B6C48B3B19A4271CC687E6CD359A69E207A355DC79A0D8A2765 *hermes-0.1.22-foss.apk
      nothex  hermes-0.1.22-other.apk
    """.trimIndent()
    assertEquals("c51679c37dcf14f2a89f6af5a3248a2a8a33a6e4edd1d28a38738707faf46d48", AppRelease.checksum(sums, "hermes-0.1.22-fcm.apk"))
    assertNotNull(AppRelease.checksum(sums, "hermes-0.1.22-foss.apk")!!.takeIf { it == it.lowercase() })
    assertNull(AppRelease.checksum(sums, "hermes-0.1.22-other.apk"))
    assertNull(AppRelease.checksum(sums, "hermes-0.1.22"))
  }
}
