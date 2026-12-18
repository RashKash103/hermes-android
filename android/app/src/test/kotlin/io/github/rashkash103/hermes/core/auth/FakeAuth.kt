package io.github.rashkash103.hermes.core.auth

import java.util.concurrent.atomic.AtomicInteger

/** Hands out [headers] in turn; [renews] says what [rejected] answers. */
class FakeAuth(private val headers: List<String?> = listOf(null), private val renews: Boolean = false) : AuthorizationSource {
  private val next = AtomicInteger(0)
  val rejections = AtomicInteger(0)
  @Volatile var refusedCalled = false

  override suspend fun header(): String? = headers[next.get().coerceAtMost(headers.lastIndex)]

  override suspend fun rejected(): Boolean {
    rejections.incrementAndGet()
    if (renews) next.incrementAndGet()
    return renews
  }

  override fun refused() {
    refusedCalled = true
  }
}
