package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.bool
import io.github.rashkash103.hermes.core.rpc.string
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Hermes' desktop as display.status describes it; the phone only watches it. */
data class DesktopStatus(
  val supported: Boolean,
  val installed: Boolean,
  val running: Boolean,
  /** What Hermes needs installed for it, when it isn't. */
  val missing: List<String>,
  /** Why it wouldn't start now (memory, say). */
  val blocker: String?,
  val geometry: String?,
  /** A person has taken over: Hermes holds the picture back while they drive. */
  val personDriving: Boolean,
) {
  companion object {
    fun parse(o: JsonObject) = DesktopStatus(
      supported = o.bool("supported") != false,
      installed = o.bool("installed") == true,
      running = o.bool("running") == true,
      missing = (o["missing"] as? JsonArray).orEmpty().mapNotNull { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() },
      blocker = o.string("blocker"),
      geometry = o.string("geometry"),
      personDriving = (o["lease"] as? JsonObject)?.string("holder") == "human",
    )
  }
}

/** One grab of the screen: the JPEG, or none and why. */
sealed interface DesktopFrame {
  class Picture(val jpeg: ByteArray) : DesktopFrame

  /** Held back while a person drives the desktop. */
  data object Held : DesktopFrame

  /** No screen is up. */
  data object Off : DesktopFrame
}

/** Hermes' desktop, to watch: its status and grabs of its screen, nothing that drives it. */
class DesktopRepository(private val gateway: Gateway) {
  suspend fun status(): DesktopStatus = DesktopStatus.parse(gateway.call("display.status").jsonObject)

  suspend fun frame(): DesktopFrame {
    val o = gateway.call("display.thumbnail").jsonObject
    if (o.string("suppressed") != null) return DesktopFrame.Held
    val url = o.string("data_url") ?: return DesktopFrame.Off
    val b64 = url.substringAfter("base64,", "")
    if (!url.startsWith("data:image/") || b64.isEmpty()) return DesktopFrame.Off
    return runCatching { DesktopFrame.Picture(java.util.Base64.getDecoder().decode(b64)) }.getOrDefault(DesktopFrame.Off)
  }
}
