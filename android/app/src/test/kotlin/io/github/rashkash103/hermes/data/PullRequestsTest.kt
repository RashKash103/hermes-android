package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.data.ThreadRepositoryTest.FakeGateway
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PullRequestsTest {
  private val url = "https://github.com/example/garden/pull/26"
  private val answer = Json.parseToJsonElement(
    """{"url":"$url","repo":"example/garden","number":26,"title":"Plant peas","state":"open","author":"sam","additions":42,"deletions":3,
       "files":2,"comments":1,"checks":{"passed":3,"failed":0,"running":1}}""",
  ).jsonObject

  @Test
  fun findsEachPullRequestLinkOnce() {
    val text = "See $url and $url, also https://github.com/o/r/pull/7. Not https://github.com/o/r/issues/3, " +
      "https://github.com/o/r/pull/7/files is the same one, https://github.com/o/../pull/1 is no repository."
    assertEquals(listOf(url, "https://github.com/o/r/pull/7"), PullRequest.linksIn(text))
  }

  @Test
  fun readsItOnceAMinute() = runTest {
    val gw = FakeGateway()
    gw.handlers["plugin.hermes-android.pull_request"] = { answer }
    var now = 0L
    val prs = PullRequests(gw) { now }
    val pr = prs.load(url).getOrThrow()
    assertEquals("Plant peas", pr.title)
    assertEquals(PullRequest.Checks(3, 0, 1), pr.checks)
    prs.load(url)
    assertEquals(1, gw.calls.size)
    now = 61_000
    prs.load(url)
    assertEquals(2, gw.calls.size)
  }

  @Test
  fun saysWhyNot() = runTest {
    val gw = FakeGateway()
    assertEquals("Pull request cards need a newer bridge.", PullRequests(gw).load(url).exceptionOrNull()?.message)
    gw.handlers["plugin.hermes-android.pull_request"] = { buildJsonObject { put("error", JsonPrimitive("GitHub has no such pull request.")) } }
    assertEquals("GitHub has no such pull request.", PullRequests(gw).load(url).exceptionOrNull()?.message)
    // An answer for somewhere else than GitHub isn't a pull request.
    gw.handlers["plugin.hermes-android.pull_request"] = { buildJsonObject { put("url", JsonPrimitive("https://evil.example/x")); put("number", JsonPrimitive(1)) } }
    assertTrue(PullRequests(gw).load(url).isFailure)
  }
}
