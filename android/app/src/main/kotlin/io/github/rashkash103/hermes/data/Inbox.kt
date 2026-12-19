package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.InboxList
import io.github.rashkash103.hermes.core.bridge.PendingRequest
import io.github.rashkash103.hermes.core.bridge.RequestDetail
import io.github.rashkash103.hermes.core.rpc.string
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** A prompt waiting for the user in some thread. */
data class InboxItem(
  val id: String,
  val sessionId: String,
  /** approval, clarify, sudo, secret, or vault.* */
  val kind: String,
  val openedAt: Instant?,
  val threadTitle: String? = null,
  /** The command of an approval or the question of a clarify; null until fetched, or for sudo and secret. */
  val text: String? = null,
) {
  /** Vault prompts can't be answered on the phone yet; the rest can. */
  val answerable: Boolean get() = kind in setOf("approval", "clarify", "sudo", "secret")
}

data class InboxState(
  val items: List<InboxItem> = emptyList(),
  /** False when the bridge can't follow Hermes (no plugin, or reconnecting): the list may be short. */
  val complete: Boolean = true,
)

/** What the inbox needs from the bridge. BridgeApi is one. */
interface InboxRemote {
  suspend fun inbox(creds: BridgeCredentials): InboxList
  suspend fun request(creds: BridgeCredentials, id: String): RequestDetail?
}

/**
 * The prompts open across every thread, from the bridge (GET /v1/inbox). It refreshes on each new
 * socket and when the hermes-android plugin's events say a prompt opened or settled; those reach
 * the app's own socket too. Each prompt's text is fetched once.
 */
@OptIn(FlowPreview::class)
class Inbox(
  private val remote: InboxRemote,
  private val credentials: suspend () -> BridgeCredentials?,
  gateway: Gateway?,
  private val scope: CoroutineScope,
) {
  private val _state = MutableStateFlow(InboxState())
  val state: StateFlow<InboxState> = _state.asStateFlow()
  private val details = mutableMapOf<String, RequestDetail>()
  private val mutex = Mutex()

  init {
    if (gateway != null) {
      scope.launch { gateway.connectedCount.collect { if (it > 0) refresh() } }
      scope.launch {
        gateway.events.filter { it.type.startsWith(PLUGIN_PROMPT_EVENTS) }.debounce(300).collect { refresh() }
      }
    }
  }

  /** Reloads the list. Failures keep the last one. */
  suspend fun refresh() = mutex.withLock {
    val creds = credentials() ?: return@withLock
    val list = try {
      remote.inbox(creds)
    } catch (_: IOException) {
      return@withLock
    }
    val open = list.requests.map { it.id }.toSet()
    details.keys.retainAll(open)
    val items = list.requests.map { r ->
      val d = details[r.id] ?: fetch(creds, r)?.also { details[r.id] = it }
      item(r, d)
    }
    _state.value = InboxState(items, complete = list.state == "watching")
  }

  /** Drops an item at once, e.g. after the user answered it; the next refresh confirms. */
  fun dismiss(id: String) = _state.update { s -> s.copy(items = s.items.filterNot { it.id == id }) }

  private suspend fun fetch(creds: BridgeCredentials, r: PendingRequest): RequestDetail? = try {
    remote.request(creds, r.id)
  } catch (_: IOException) {
    null
  }

  companion object {
    private const val PLUGIN_PROMPT_EVENTS = "plugin.hermes-android.prompt."

    internal fun item(r: PendingRequest, d: RequestDetail?): InboxItem {
      val p = d?.payload
      val text = when (r.kind) {
        "approval" -> p?.string("command")
        "clarify" -> p?.string("question") ?: (p?.get("questions") as? JsonArray)?.firstOrNull()?.let {
          (it as? JsonObject)?.string("question")
        }
        "sudo" -> p?.string("command")
        "secret" -> p?.string("env_var")
        else -> null
      }
      return InboxItem(
        id = r.id,
        sessionId = r.sessionId,
        kind = r.kind,
        openedAt = runCatching { Instant.parse(r.openedAt) }.getOrNull(),
        threadTitle = d?.title?.takeIf { it.isNotBlank() },
        text = text?.takeIf { it.isNotBlank() },
      )
    }
  }
}
