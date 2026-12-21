package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.ui.artifacts.ArtifactKind
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class ArtifactLibraryTest {
  @Test
  fun listsWhatThePluginKeepsSkippingWhatItCantShow() = runTest {
    val g = ThreadRepositoryTest.FakeGateway().apply {
      handlers[ArtifactLibrary.METHOD] = {
        GatewayJson.parseToJsonElement(
          """{"artifacts":[
            {"id":"releases","ref":"abc","title":"Releases","kind":"dashboard","version":14,"updated_at":1766160000.5,"owner":"release-tracker"},
            {"id":"plan","title":"","kind":"markdown"},
            {"id":"odd","title":"Odd","kind":"pdf"},
            {"title":"No id","kind":"svg"}
          ]}""",
        )
      }
    }
    val list = ArtifactLibrary(g).list()
    assertEquals(listOf("releases", "plan"), list.map { it.id })
    assertEquals(14, list[0].version)
    assertEquals("release-tracker", list[0].owner)
    assertEquals(1766160000500L, list[0].updatedAt?.toEpochMilli())
    // A blank title reads as its kind; a missing ref is the one a pin computes.
    assertEquals("Document", list[1].title)
    assertEquals(ArtifactKind.Markdown, list[1].kind)
    assertEquals(PinRepository.refOf("tool:plan"), list[1].ref)
  }

  @Test
  fun archivesAndDeletesByIdAndSaysWhyItCouldNot() = runTest {
    val g = ThreadRepositoryTest.FakeGateway()
    val sent = mutableListOf<String>()
    g.handlers[ArtifactLibrary.ARCHIVE] = { sent += it.toString(); GatewayJson.parseToJsonElement("""{"ok":true}""") }
    g.handlers[ArtifactLibrary.DELETE] = { GatewayJson.parseToJsonElement("""{"error":"Hermes couldn't delete that."}""") }
    val library = ArtifactLibrary(g)
    library.setArchived("plan", true)
    assertEquals(listOf("""{"id":"plan","archived":true}"""), sent)
    val why = runCatching { library.delete("plan") }.exceptionOrNull()
    assertEquals("Hermes couldn't delete that.", why?.message)
    g.handlers[ArtifactLibrary.DELETE] = { throw RpcException(-32000, "no", buildJsonObject { put("reason", "method_not_allowed") }) }
    assertEquals(ArtifactLibrary.NEEDS_UPDATE, runCatching { library.delete("plan") }.exceptionOrNull()?.message)
  }

  @Test
  fun saysWhatIsMissingWhenThePluginOrBridgeIsOld() = runTest {
    suspend fun failing(e: RpcException): String? {
      val g = ThreadRepositoryTest.FakeGateway().apply { handlers[ArtifactLibrary.METHOD] = { throw e } }
      return try {
        ArtifactLibrary(g).list()
        fail("expected a failure")
        null
      } catch (u: ArtifactLibraryUnavailable) {
        u.message
      }
    }
    assertEquals(ArtifactLibrary.NEEDS_PLUGIN, failing(RpcException(-32601, "unknown method", null)))
    assertEquals(
      ArtifactLibrary.NEEDS_BRIDGE,
      failing(RpcException(4003, "not available", buildJsonObject { put("reason", "method_not_allowed") })),
    )
  }
}
