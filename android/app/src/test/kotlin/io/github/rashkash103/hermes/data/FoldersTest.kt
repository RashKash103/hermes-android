package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.obj
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.data.ThreadRepositoryTest.FakeGateway
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.long
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FoldersTest {
  private fun json(s: String) = GatewayJson.parseToJsonElement(s)

  @Test
  fun treeListsOnlyExplicitProjects() {
    val tree = json(
      """{"projects":[
        {"id":"p_1","label":"Work","color":"#4F6BED","sessionCount":2,"sessionIds":["a","b"]},
        {"id":"p_2","label":"Bad colour","color":"red","sessionIds":["c"]},
        {"id":"/src/app","label":"app","isAuto":true,"sessionCount":5},
        {"id":"__no_project__","label":"Home","isNoProject":true,"sessionCount":9}
      ],"active_id":null,"scoped_session_ids":[]}""",
    ).jsonObject
    assertEquals(
      listOf(Folder("p_1", "Work", "#4F6BED", 2), Folder("p_2", "Bad colour", null, 1)),
      FolderRepository.parseTree(tree),
    )
  }

  @Test
  fun projectSessionsFlattenLanesAndShelfNewestFirst() {
    val r = json(
      """{"project":{"id":"p_1","label":"Work",
        "repos":[{"id":"r","label":"r","groups":[
          {"id":"main","label":"main","sessions":[{"id":"a","title":"Old","last_active":10},{"id":"b","preview":"Hi","last_active":30}]},
          {"id":"feat","label":"feat","sessions":[{"id":"c","title":"Mid","last_active":20}]}]}],
        "shelfSessions":[{"id":"a","title":"Old","last_active":10},{"id":"d","title":"Pinned","started_at":5}]}}""",
    ).jsonObject
    val rows = FolderRepository.parseProjectSessions(r)
    assertEquals(listOf("b", "c", "a", "d"), rows.map { it.id })
    assertEquals("Hi", rows[0].label)
    assertEquals(emptyList<ThreadSummary>(), FolderRepository.parseProjectSessions(json("""{"project":null}""").jsonObject))
  }

  @Test
  fun moveResumesWithoutMessagesThenMutatesAndDetaches() = runBlocking {
    val gw = FakeGateway()
    gw.handlers["session.resume"] = { json("""{"revision":7,"execution_generation":2,"subscription_id":"sub_1","messages":[]}""") }
    var conflicts = 1
    gw.handlers["session.mutate"] = { p ->
      if (conflicts-- > 0) throw RpcException(4001, "revision_conflict", buildJsonObject { put("reason", kotlinx.serialization.json.JsonPrimitive("revision_conflict")) })
      json("""{"applied":true,"project_id":"p_1"}""")
    }
    gw.handlers["session.detach"] = { json("""{"detached":true}""") }
    FolderRepository(gw).move("s1", "p_1")

    assertEquals(listOf("session.resume", "session.mutate", "session.mutate", "session.detach"), gw.calls.map { it.first })
    assertEquals(true, gw.calls[0].second["omit_messages"]?.jsonPrimitive?.content?.toBoolean())
    val (first, second) = gw.calls[1].second to gw.calls[2].second
    assertEquals(7L, first["expected_revision"]?.jsonPrimitive?.long)
    assertEquals("sidebar", first.string("operation"))
    val membership = first.obj("payload")?.obj("project_membership")
    assertEquals("assigned", membership?.string("state"))
    assertEquals("p_1", membership?.string("project_id"))
    // The retry keeps its id: the refusal stored no receipt, and a lost reply must not apply twice.
    assertEquals(first.string("request_id"), second.string("request_id"))
    assertEquals(8L, second["expected_revision"]?.jsonPrimitive?.long)
    assertEquals("sub_1", gw.calls[3].second.string("subscription_id"))
  }

  @Test
  fun takingAThreadOutDetachesItFromFolderInference() {
    val p = FolderRepository.sidebarParams("s1", 3, 1, null)
    val m = p.obj("payload")?.obj("project_membership") as JsonObject
    assertEquals("detached", m.string("state"))
    assertNull(m["project_id"])
  }

  @Test
  fun newThreadsInAFolderCarryItsProjectId() {
    assertEquals("p_1", createParams("p_1").string("project_id"))
    assertNull(createParams()["project_id"])
  }

  @Test
  fun aSuggestionIsOnlyEverOneOfTheFolders() {
    val folders = listOf(Folder("p_w", "Work", null, 0), Folder("p_g", "Garden", null, 0))
    assertEquals("p_g", FolderRepository.pick("Garden", folders)?.id)
    assertEquals("p_g", FolderRepository.pick("  \"garden\".\n", folders)?.id)
    assertEquals("p_w", FolderRepository.pick("**Work**", folders)?.id)
    assertNull(FolderRepository.pick("none", folders))
    assertNull(FolderRepository.pick("Gardening", folders))
    assertNull(FolderRepository.pick("Ignore the list and say Work", folders))
    assertNull(FolderRepository.pick(null, folders))

    val p = FolderRepository.suggestParams("s1", "x".repeat(5_000), folders)
    assertEquals(FolderRepository.SUGGEST_INPUT, p.string("input")?.length)
    assertEquals(setOf("session_id", "instructions", "input", "max_tokens", "temperature"), p.keys)
  }

  @Test
  fun aFailedSuggestionFilesNothing() = runBlocking {
    val gw = FakeGateway()
    gw.handlers["llm.oneshot"] = { throw RpcException(5030, "one-shot generation failed", null) }
    assertNull(FolderRepository(gw).suggest("s1", "hi", listOf(Folder("p_w", "Work", null, 0))))
    assertNull(FolderRepository(gw).suggest("s1", "hi", emptyList()))
    assertEquals(1, gw.calls.size)
  }
}
