package io.github.rashkash103.hermes.core.rpc

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Sends text frames. Returns false if the frame could not be queued. */
fun interface FrameSender {
  fun send(text: String): Boolean
}

/**
 * JSON-RPC 2.0 over one socket: correlates responses by id, and splits incoming
 * notifications into [events] and server requests into [serverRequests].
 * Transport-agnostic so it can be tested without a socket.
 */
class RpcEngine(private val sender: FrameSender) {
  private val nextId = AtomicLong(1)
  private val pending = ConcurrentHashMap<String, CompletableDeferred<JsonElement>>()

  private val _events = MutableSharedFlow<GatewayEvent>(
    extraBufferCapacity = 1024,
    onBufferOverflow = BufferOverflow.SUSPEND,
  )
  val events: SharedFlow<GatewayEvent> = _events.asSharedFlow()

  private val _serverRequests = MutableSharedFlow<ServerRequest>(extraBufferCapacity = 64)
  val serverRequests: SharedFlow<ServerRequest> = _serverRequests.asSharedFlow()

  /** Sends a request and suspends until its response. Throws [RpcException] on an error response. */
  suspend fun call(method: String, params: JsonObject = JsonObject(emptyMap()), timeoutMs: Long = 30_000): JsonElement {
    val id = nextId.getAndIncrement()
    val deferred = CompletableDeferred<JsonElement>()
    pending[id.toString()] = deferred
    try {
      val frame = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("method", method)
        put("params", params)
      }
      if (!sender.send(frame.toString())) throw ConnectionClosedException()
      return withTimeout(timeoutMs) { deferred.await() }
    } finally {
      pending.remove(id.toString())
    }
  }

  /** Answers a server request with a result. */
  fun respond(id: String, result: JsonElement): Boolean = sender.send(
    buildJsonObject {
      put("jsonrpc", "2.0")
      put("id", id)
      put("result", result)
    }.toString(),
  )

  /** Declines a server request, so the agent does not wait for it. */
  fun decline(id: String, code: Int = RpcException.UNKNOWN_METHOD, message: String = "not supported"): Boolean =
    sender.send(
      buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("error", buildJsonObject { put("code", code); put("message", message) })
      }.toString(),
    )

  /** Feeds one incoming text frame. Returns the parsed event, if it was one. */
  suspend fun receive(text: String): GatewayEvent? {
    val frame = runCatching { GatewayJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
    val method = frame.string("method")
    val idElement = frame["id"]
    val id = (idElement as? JsonPrimitive)?.contentOrNull
    if (method == null) {
      // A response.
      val waiter = id?.let { pending[it] } ?: return null
      val error = frame["error"] as? JsonObject
      if (error != null) {
        waiter.completeExceptionally(
          RpcException(
            code = (error["code"] as? JsonPrimitive)?.intOrNull ?: 0,
            message = error.string("message") ?: "error",
            data = error["data"] as? JsonObject,
          ),
        )
      } else {
        waiter.complete(frame["result"] ?: JsonNull)
      }
      return null
    }
    val params = frame["params"] as? JsonObject ?: JsonObject(emptyMap())
    if (id != null && idElement !is JsonNull) {
      _serverRequests.emit(ServerRequest(id, method, params))
      return null
    }
    if (method == "event") {
      val event = GatewayEvent.parse(params) ?: return null
      _events.emit(event)
      return event
    }
    return null
  }

  /** Fails every outstanding call, e.g. when the socket closes. */
  fun failAll(cause: Throwable = ConnectionClosedException()) {
    pending.values.forEach { it.completeExceptionally(cause) }
    pending.clear()
  }

  val pendingCount: Int get() = pending.size
}

class ConnectionClosedException : Exception("connection closed")
