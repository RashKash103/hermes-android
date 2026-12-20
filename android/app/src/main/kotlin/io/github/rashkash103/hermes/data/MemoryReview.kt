package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.BridgeException
import io.github.rashkash103.hermes.core.bridge.MemoryWrite
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.core.signing.Unlock
import java.security.InvalidKeyException
import java.security.Signature
import kotlinx.coroutines.CancellationException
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

/** What the memory review needs from the bridge. BridgeApi is one. */
interface MemoryRemote {
  suspend fun memoryPending(creds: BridgeCredentials): List<MemoryWrite>
  suspend fun approveMemory(creds: BridgeCredentials, id: String, sign: (ByteArray) -> ByteArray): String
  suspend fun rejectMemory(creds: BridgeCredentials, id: String)
}

data class MemoryReviewState(
  val writes: List<MemoryWrite> = emptyList(),
  val loaded: Boolean = false,
  /** Writes with a verdict on its way, by id. */
  val busy: Set<String> = emptySet(),
  val error: String? = null,
  /** Writes Hermes refused to apply, by id, until they're discarded or gone. */
  val problems: Map<String, MemoryProblem> = emptyMap(),
)

/**
 * Why Hermes didn't apply a write. [stale]: it no longer matches memory (an entry it edits
 * changed after Hermes asked), so approving it again can't work; only discarding clears it.
 */
data class MemoryProblem(val stale: Boolean, val reason: String)

/** How a verdict went. */
sealed interface MemoryOutcome {
  /** Applied; [report] is Hermes' note on any entry it overwrote or removed, else blank. */
  data class Remembered(val report: String) : MemoryOutcome

  data object Discarded : MemoryOutcome

  /** The user backed out of the biometric prompt: nothing was sent. */
  data object Cancelled : MemoryOutcome

  /** Approved or rejected elsewhere already. */
  data object Gone : MemoryOutcome

  data class Failed(val message: String) : MemoryOutcome
}

/**
 * The memory writes Hermes staged for the user to review (memory.write_approval): what it would
 * add to its notes or to what it knows about the user, and what it would overwrite or forget.
 * Remembering one needs biometrics, which unlock one use of the approval key; discarding doesn't.
 * The list reloads on each new socket and after Hermes' memory tool runs.
 */
@OptIn(FlowPreview::class)
class MemoryReview(
  private val remote: MemoryRemote,
  private val credentials: suspend () -> BridgeCredentials?,
  private val newSignature: () -> Signature,
  private val unlock: suspend (title: String, subtitle: String, signature: Signature) -> Unlock,
  gateway: Gateway?,
  scope: CoroutineScope,
) {
  private val _state = MutableStateFlow(MemoryReviewState())
  val state: StateFlow<MemoryReviewState> = _state.asStateFlow()
  private val mutex = Mutex()

  init {
    if (gateway != null) {
      scope.launch { gateway.connectedCount.collect { if (it > 0) refresh() } }
      scope.launch {
        gateway.events
          .filter { it.type == "tool.complete" && (it.payload.string("name") ?: it.payload.string("tool_name")) == MEMORY_TOOL }
          .debounce(300)
          .collect { refresh() }
      }
    }
  }

  /** Reloads the list. A failure keeps the last one and says why. */
  suspend fun refresh() = mutex.withLock {
    val creds = credentials() ?: return@withLock
    try {
      val writes = remote.memoryPending(creds)
      _state.update { s ->
        val ids = writes.mapTo(HashSet()) { it.id }
        s.copy(writes = writes, loaded = true, error = null, problems = s.problems.filterKeys { it in ids })
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      _state.update { it.copy(loaded = true, error = "Couldn't load what Hermes wants to remember.") }
    }
  }

  suspend fun remember(write: MemoryWrite): MemoryOutcome {
    val creds = credentials() ?: return MemoryOutcome.Failed("This phone isn't paired")
    val signature = try {
      newSignature()
    } catch (e: InvalidKeyException) {
      return MemoryOutcome.Failed(
        "Your biometrics changed, so this phone's approval key stopped working. Unpair and pair again to approve from it.",
      )
    } catch (e: Exception) {
      return MemoryOutcome.Failed("The approval key isn't available: ${e.message}")
    }
    val signed = when (val u = unlock(TITLE, subtitle(write), signature)) {
      is Unlock.Unlocked -> u.signature
      Unlock.Cancelled -> return MemoryOutcome.Cancelled
      is Unlock.Failed -> return MemoryOutcome.Failed(u.message)
    }
    return verdict(write.id) {
      val report = remote.approveMemory(creds, write.id) { data ->
        signed.update(data)
        signed.sign()
      }
      MemoryOutcome.Remembered(report.lines().drop(1).joinToString("\n").trim())
    }
  }

  suspend fun discard(write: MemoryWrite): MemoryOutcome {
    val creds = credentials() ?: return MemoryOutcome.Failed("This phone isn't paired")
    return verdict(write.id) {
      remote.rejectMemory(creds, write.id)
      MemoryOutcome.Discarded
    }
  }

  private suspend fun verdict(id: String, send: suspend () -> MemoryOutcome): MemoryOutcome {
    _state.update { it.copy(busy = it.busy + id) }
    var problem: MemoryProblem? = null
    val outcome = try {
      send()
    } catch (e: CancellationException) {
      throw e
    } catch (e: BridgeException) {
      when {
        e.status == 404 -> MemoryOutcome.Gone
        e.status == 409 -> {
          // The bridge sends Hermes' own reason; the card keeps it, the snackbar says it short.
          problem = MemoryProblem(stale = e.error == "stale", reason = e.message.ifBlank { "Hermes didn't say why." })
          MemoryOutcome.Failed(if (problem.stale) "Out of date: discard it" else "Hermes didn't apply it")
        }
        else -> MemoryOutcome.Failed(e.message)
      }
    } catch (e: Exception) {
      MemoryOutcome.Failed("Couldn't reach the bridge. Nothing changed.")
    }
    _state.update { s ->
      val settled = outcome is MemoryOutcome.Remembered || outcome == MemoryOutcome.Discarded || outcome == MemoryOutcome.Gone
      s.copy(
        busy = s.busy - id,
        writes = if (settled) s.writes.filterNot { it.id == id } else s.writes,
        problems = when {
          problem != null -> s.problems + (id to problem)
          settled -> s.problems - id
          else -> s.problems
        },
      )
    }
    return outcome
  }

  companion object {
    const val MEMORY_TOOL = "memory"
    const val TITLE = "Let Hermes remember this?"
    private const val SUBTITLE = 200

    /** What the biometric prompt shows: the text that would be written, or what it would forget. */
    fun subtitle(write: MemoryWrite): String {
      val op = write.ops.firstOrNull() ?: return write.summary.take(SUBTITLE)
      val text = when (op.action) {
        "remove" -> "Forget: " + (op.entry ?: op.oldText).orEmpty()
        else -> op.content.orEmpty()
      }
      val more = if (write.ops.size > 1) " (+${write.ops.size - 1} more)" else ""
      return (text + more).take(SUBTITLE)
    }
  }
}
