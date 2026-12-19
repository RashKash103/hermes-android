package io.github.rashkash103.hermes.push

/**
 * Gets this phone a push target and gives it to the bridge (PUT /v1/devices/{id}/push). The foss
 * build uses UnifiedPush, the fcm build Firebase; each flavor binds its own.
 */
interface PushRegistrar {
  /** Which transport this build uses, for Settings. */
  val transport: String

  /** Registers, or refreshes the registration. Safe to call often. */
  fun register()

  /** Stops pushes to this phone, e.g. on unpair. */
  fun unregister()
}
