package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.bridge.StateWrite
import io.github.rashkash103.hermes.core.bridge.UserState
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StarredModelsTest {
  private class Bridge(var revision: Long = 0, var state: JsonObject = JsonObject(mapOf("pins" to JsonArray(emptyList())))) : StateRemote {
    var before: (() -> Unit)? = null

    override suspend fun get() = UserState(revision, state)

    override suspend fun put(revision: Long, state: JsonObject): StateWrite {
      before?.invoke()
      before = null
      if (revision != this.revision) return StateWrite.Conflict(UserState(this.revision, this.state))
      this.revision++
      this.state = state
      return StateWrite.Saved(this.revision)
    }
  }

  private class Cache : PinCache {
    val files = HashMap<String, String>()

    override suspend fun clear() = files.clear()

    override suspend fun read(name: String) = files[name]

    override suspend fun write(name: String, text: String) {
      files[name] = text
    }

    override suspend fun delete(name: String) {
      files.remove(name)
    }
  }

  @Test
  fun starsFollowTheUserAndKeepTheRestOfTheState() = runBlocking {
    val bridge = Bridge()
    val phone = StarredModels({ bridge }, Cache())
    assertNull(phone.toggle("anthropic/claude-sonnet-5-5"))
    // Another phone starred one meanwhile: both stay.
    bridge.before = {
      bridge.revision++
      bridge.state = JsonObject(bridge.state + ("starred_models" to JsonArray(listOf("anthropic/claude-sonnet-5-5", "deepseek/chat").map(::JsonPrimitive))))
    }
    assertNull(phone.toggle("openai/gpt"))
    assertEquals(setOf("anthropic/claude-sonnet-5-5", "deepseek/chat", "openai/gpt"), phone.starred.value)
    assertEquals(JsonArray(emptyList()), bridge.state["pins"])

    assertNull(phone.toggle("deepseek/chat"))
    val other = StarredModels({ bridge }, Cache())
    other.load()
    assertEquals(setOf("anthropic/claude-sonnet-5-5", "openai/gpt"), other.starred.value)
  }

  @Test
  fun offlineTheCachedStarsShow() = runBlocking {
    val cache = Cache()
    StarredModels({ Bridge() }, cache).toggle("p/m")
    val offline = StarredModels({ null }, cache)
    offline.load()
    assertEquals(setOf("p/m"), offline.starred.value)
  }
}
