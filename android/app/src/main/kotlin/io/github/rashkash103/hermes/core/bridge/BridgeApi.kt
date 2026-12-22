package io.github.rashkash103.hermes.core.bridge

import androidx.core.net.toUri
import io.github.rashkash103.hermes.core.auth.AuthMethod
import io.github.rashkash103.hermes.core.auth.AuthorizationSource
import io.github.rashkash103.hermes.core.auth.SignInRequiredException
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.signing.KeyKind
import io.github.rashkash103.hermes.core.signing.RequestAuthenticator
import io.github.rashkash103.hermes.core.signing.RequestSigner
import io.github.rashkash103.hermes.core.signing.SigningScheme
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Where the bridge is and who this device is. */
data class BridgeCredentials(val bridgeUrl: String, val deviceId: String)

/**
 * The contents of a pairing QR code: `hermesbridge://pair?v=1&url=…&code=…`, plus the bridge's
 * sign-in method when it asks for one. [auth] is null when the code doesn't say (typed codes).
 */
data class PairingInvite(val bridgeUrl: String, val code: String, val auth: AuthMethod? = null) {
  companion object {
    /** Parses a scanned or pasted invite. Returns null if it is not one. */
    fun parse(text: String, uriParser: (String) -> UriParts? = ::androidUri): PairingInvite? {
      val parts = uriParser(text.trim()) ?: return null
      if (parts.scheme != "hermesbridge" || parts.host != "pair" || parts.query["v"] != "1") return null
      val url = parts.query["url"]?.takeIf(::isBridgeUrl) ?: return null
      val code = parts.query["code"]?.takeIf { it.isNotBlank() } ?: return null
      return PairingInvite(url.trimEnd('/'), code.trim().uppercase(), AuthMethod.fromInvite(parts.query))
    }

    /** https, or http only for the emulator's host loopback and localhost during development. */
    fun isBridgeUrl(url: String): Boolean {
      val parsed = runCatching { java.net.URI(url) }.getOrNull() ?: return false
      return when (parsed.scheme) {
        "https" -> !parsed.host.isNullOrEmpty()
        "http" -> parsed.host in setOf("10.0.2.2", "localhost", "127.0.0.1")
        else -> false
      }
    }

    private fun androidUri(text: String): UriParts? = runCatching {
      val uri = text.toUri()
      UriParts(uri.scheme, uri.host, uri.queryParameterNames.associateWith { uri.getQueryParameter(it) ?: "" })
    }.getOrNull()
  }
}

data class UriParts(val scheme: String?, val host: String?, val query: Map<String, String>)

class BridgeException(val status: Int, val error: String, override val message: String) : IOException(message)

/** The Matrix DM's current Hermes session, and the sessions it replaced after a /new. */
@Serializable
data class MainThread(
  @SerialName("session_key") val sessionKey: String,
  @SerialName("session_id") val sessionId: String,
  @SerialName("previous_session_ids") val previousSessionIds: List<String> = emptyList(),
)

/** A phone paired as the same user (GET /v1/devices). */
@Serializable
data class PairedDevice(
  val id: String,
  val name: String,
  @SerialName("created_at") val createdAt: String,
  @SerialName("last_seen_at") val lastSeenAt: String? = null,
  val push: String = "none",
  @SerialName("this_device") val thisDevice: Boolean = false,
)

/** A prompt open in some thread (GET /v1/inbox). */
@Serializable
data class PendingRequest(
  val id: String,
  val kind: String,
  @SerialName("session_id") val sessionId: String,
  @SerialName("execution_generation") val generation: Long = 0,
  @SerialName("opened_at") val openedAt: String,
)

/** GET /v1/inbox. [state] is "watching" unless the list may be incomplete. */
/** One change a staged memory write makes: add, replace, patch or remove. */
@Serializable
data class MemoryOp(
  val action: String,
  val content: String? = null,
  @SerialName("old_text") val oldText: String? = null,
  /** The whole entry a replace, patch or remove applies to, as it was when Hermes staged it. */
  val entry: String? = null,
)

/** A memory write Hermes staged for review (GET /v1/memory/pending). */
@Serializable
data class MemoryWrite(
  val id: String,
  /** "user" (what Hermes knows about the user) or "memory" (its own notes). */
  val target: String = "memory",
  val summary: String = "",
  /** "foreground" (a conversation) or "background_review". */
  val origin: String = "foreground",
  /** Unix seconds. */
  @SerialName("created_at") val createdAt: Double = 0.0,
  val ops: List<MemoryOp> = emptyList(),
)

@Serializable
data class MemoryWrites(val writes: List<MemoryWrite> = emptyList())

@Serializable
data class MemoryReport(val report: String = "")

@Serializable
data class InboxList(val requests: List<PendingRequest> = emptyList(), val state: String = "watching")

/** One open prompt with Hermes' own payload for it (GET /v1/requests/{id}). */
@Serializable
data class RequestDetail(
  val id: String,
  val kind: String,
  @SerialName("session_id") val sessionId: String,
  @SerialName("execution_generation") val generation: Long = 0,
  val title: String? = null,
  val payload: JsonObject = JsonObject(emptyMap()),
)

/** GET /v1/sessions/{id}/summary. */
@Serializable
data class ThreadSummary(
  @SerialName("session_id") val sessionId: String,
  val title: String? = null,
  val preview: String? = null,
)

/** An artifact as the hermes-android plugin keeps it (GET /v1/artifacts/{id}). */
@Serializable
data class StoredArtifact(
  val id: String,
  val title: String,
  val kind: String,
  val content: String,
  val version: Int = 0,
  @SerialName("updated_at") val updatedAt: Double? = null,
  /** When a live dashboard's script last ran; null for one without. */
  @SerialName("refreshed_at") val refreshedAt: Double? = null,
  /** Why a refresh gave nothing newer. */
  val problem: String? = null,
)

/** One of the newest threads (GET /v1/sessions/recent), for the home-screen widget. */
@Serializable
data class RecentThread(
  @SerialName("session_id") val sessionId: String,
  val title: String? = null,
  val preview: String? = null,
  @SerialName("last_active_at") val lastActive: Double? = null,
  val running: Boolean = false,
)

/** Where a turn stands for a caller waiting on it (POST …/messages with wait_s, GET …/reply). */
@Serializable
data class ThreadReplyWait(val status: String, val reply: String = "")

@Serializable
data class RecentThreads(val sessions: List<RecentThread> = emptyList())

/** A pairing code one phone made for the next (POST /v1/pairing-codes). */
@Serializable
data class DeviceInvite(val code: String, val invite: String, @SerialName("expires_at") val expiresAt: String)

/** What the app keeps for the user across phones, at a revision (GET /v1/state). */
@Serializable
data class UserState(val revision: Long, val state: JsonObject)

/** A PUT /v1/state answer: saved at [Saved.revision], or another phone wrote first. */
sealed interface StateWrite {
  data class Saved(val revision: Long) : StateWrite
  data class Conflict(val current: UserState) : StateWrite
}

/**
 * Whether a response means the sign-in was refused rather than the device signature: the bridge's
 * own sign-in errors, a proxy's bare 401, or a proxy redirecting to its login page.
 */
internal fun isSignInRejection(code: Int, errorCode: String?): Boolean =
  code in 300..399 || (code == 401 && errorCode != "unauthorized")

/** The bridge's REST endpoints (contract/bridge-api.yaml). */
class BridgeApi(
  client: OkHttpClient,
  private val signer: RequestSigner,
  private val authenticator: RequestAuthenticator,
  private val auth: AuthorizationSource,
) {
  // A proxy's redirect to its login page must surface as a refusal, not be followed.
  private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

  @Serializable
  private data class PairResponse(@SerialName("device_id") val deviceId: String)

  @Serializable
  private data class ErrorBody(val error: String = "error", val message: String = "")

  /** Creates the device keys if needed and registers them with the bridge. Returns the device ID. */
  suspend fun pair(invite: PairingInvite, deviceName: String): String = withContext(Dispatchers.IO) {
    signer.ensureKeys()
    val body = buildJsonObject {
      put("code", invite.code)
      put("name", deviceName.take(64))
      put("device_key", SigningScheme.encode(signer.publicKey(KeyKind.Device)))
      put("approval_key", SigningScheme.encode(signer.publicKey(KeyKind.Approval)))
    }.toString()
    val (code, text) = execute { authorization ->
      Request.Builder()
        .url(invite.bridgeUrl + "/v1/pair")
        .post(body.toRequestBody(JSON))
        .apply { authorization?.let { header("Authorization", it) } }
        .build()
    }
    if (code != 201) throw parseError(code, text)
    GatewayJson.decodeFromString<PairResponse>(text).deviceId
  }

  /**
   * Whether the invite's code can still pair a phone, asked before any sign-in: false when the bridge
   * says it's unknown, expired or used; null when it can't say (a bridge too old to have the check,
   * or a proxy in the way), and pairing goes on as before.
   */
  suspend fun codeLive(invite: PairingInvite): Boolean? = withContext(Dispatchers.IO) {
    val body = buildJsonObject { put("code", invite.code) }.toString()
    val request = Request.Builder().url(invite.bridgeUrl.trimEnd('/') + "/v1/pairing-codes/check").post(body.toRequestBody(JSON)).build()
    runCatching {
      client.newCall(request).execute().use { response ->
        if (response.code != 200) return@use null
        val json = GatewayJson.parseToJsonElement(response.body.string()) as? kotlinx.serialization.json.JsonObject
        (json?.get("valid") as? kotlinx.serialization.json.JsonPrimitive)?.content?.toBooleanStrictOrNull()
      }
    }.getOrNull()
  }

  /**
   * Asks the bridge which sign-in it wants. Null when something else answered, such as a proxy
   * that requires a sign-in before anything reaches the bridge.
   */
  suspend fun authMethod(bridgeUrl: String): AuthMethod? = withContext(Dispatchers.IO) {
    val request = Request.Builder().url(bridgeUrl.trimEnd('/') + "/v1/auth").get().build()
    runCatching {
      client.newCall(request).execute().use { response ->
        if (response.code != 200) null else AuthMethod.fromJson(response.body.string())
      }
    }.getOrElse { if (it is IOException) throw it else null }
  }

  /** Reports the session shown in the foreground, or null when none is. */
  suspend fun setForeground(creds: BridgeCredentials, sessionId: String?) =
    signed(creds, "PUT", "/v1/devices/self/foreground", buildJsonObject { put("session_id", sessionId) })

  /** Sets the device's push transport. */
  suspend fun setPush(creds: BridgeCredentials, body: JsonObject) =
    signed(creds, "PUT", "/v1/devices/${creds.deviceId}/push", body)

  /** The Main thread, or null when the bridge has none (no Matrix DM yet, or not configured). */
  suspend fun main(creds: BridgeCredentials): MainThread? = try {
    GatewayJson.decodeFromString<MainThread>(signed(creds, "GET", "/v1/main", null))
  } catch (e: BridgeException) {
    if (e.status == 404) null else throw e
  }

  /** The prompts open across every thread, oldest first. */
  suspend fun inbox(creds: BridgeCredentials): InboxList =
    GatewayJson.decodeFromString(signed(creds, "GET", "/v1/inbox", null))

  /** One open prompt's payload, or null once it is no longer open. */
  suspend fun request(creds: BridgeCredentials, id: String): RequestDetail? = try {
    GatewayJson.decodeFromString<RequestDetail>(signed(creds, "GET", "/v1/requests/${java.net.URLEncoder.encode(id, "UTF-8")}", null))
  } catch (e: BridgeException) {
    if (e.status == 404) null else throw e
  }

  /** Answers a question Hermes asked (POST /v1/requests/{id}/answer); never an approval. */
  suspend fun answer(creds: BridgeCredentials, promptId: String, sessionId: String, generation: Long, answer: String) {
    signed(
      creds,
      "POST",
      "/v1/requests/${java.net.URLEncoder.encode(promptId, "UTF-8")}/answer",
      buildJsonObject {
        put("session_id", sessionId)
        put("execution_generation", generation)
        put("answer", answer)
      },
    )
  }

  /** A thread's title and the start of its last reply, for a notification. Null if it's gone. */
  suspend fun summary(creds: BridgeCredentials, sessionId: String): ThreadSummary? = try {
    GatewayJson.decodeFromString<ThreadSummary>(signed(creds, "GET", "/v1/sessions/${enc(sessionId)}/summary", null))
  } catch (e: BridgeException) {
    if (e.status == 404) null else throw e
  }

  /** The plugin's newest copy of an artifact (GET /v1/artifacts/{id}), for the widget. Null if none. */
  suspend fun artifact(creds: BridgeCredentials, id: String): StoredArtifact? = try {
    GatewayJson.decodeFromString<StoredArtifact>(signed(creds, "GET", "/v1/artifacts/${enc(id)}", null))
  } catch (e: BridgeException) {
    if (e.status == 404) null else throw e
  }

  /**
   * The artifact after its own script has run again (POST /v1/artifacts/{id}/refresh), for the
   * widget; one still fresh comes back as it is unless [force], one with no script as it's kept.
   * Null if none. A bridge too old for it serves the kept copy.
   */
  suspend fun refreshArtifact(creds: BridgeCredentials, id: String, force: Boolean): StoredArtifact? = try {
    GatewayJson.decodeFromString<StoredArtifact>(
      signed(creds, "POST", "/v1/artifacts/${enc(id)}/refresh", buildJsonObject { put("force", force) }),
    )
  } catch (e: BridgeException) {
    if (e.status == 404 || e.status == 405) artifact(creds, id) else throw e
  }

  /** A progress tracker by ref (GET /v1/progress/{ref}), for a pinned one's lock-screen notification. Null if gone. */
  suspend fun progress(creds: BridgeCredentials, ref: String): io.github.rashkash103.hermes.data.Tracker? = try {
    (GatewayJson.parseToJsonElement(signed(creds, "GET", "/v1/progress/${enc(ref)}", null)) as? JsonObject)
      ?.let(io.github.rashkash103.hermes.data.Tracker::parse)
  } catch (e: BridgeException) {
    if (e.status == 404) null else throw e
  }

  /** What a routine asks this phone (GET /v1/phone/asks/{id}), by the id its push carried. Null once it's gone. */
  suspend fun phoneAsk(creds: BridgeCredentials, id: String): JsonObject? = try {
    GatewayJson.parseToJsonElement(signed(creds, "GET", "/v1/phone/asks/${enc(id)}", null)) as? JsonObject
  } catch (e: BridgeException) {
    if (e.status == 404) null else throw e
  }

  /** The phone's answer to a routine's ask ({ok, value} or {ok: false, error}); false if it isn't waiting any more. */
  suspend fun answerPhoneAsk(creds: BridgeCredentials, id: String, answer: JsonObject): Boolean = try {
    signed(creds, "POST", "/v1/phone/asks/${enc(id)}/answer", answer)
    true
  } catch (e: BridgeException) {
    if (e.status == 404) false else throw e
  }

  /** The bridge's own version (GET /v1/about); null from a bridge too old to say. */
  suspend fun about(creds: BridgeCredentials): String? = try {
    (GatewayJson.parseToJsonElement(signed(creds, "GET", "/v1/about", null)) as? JsonObject)
      ?.get("bridge")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull }
  } catch (e: BridgeException) {
    if (e.status == 404) null else throw e
  }

  /** The newest threads, as Hermes' own picker orders them. */
  suspend fun recent(creds: BridgeCredentials, limit: Int): List<RecentThread> =
    GatewayJson.decodeFromString<RecentThreads>(signed(creds, "GET", "/v1/sessions/recent?limit=$limit", null)).sessions

  /** Sends [text] to a thread as the user, e.g. a reply from a notification. */
  suspend fun sendMessage(creds: BridgeCredentials, sessionId: String, text: String, submissionId: String? = null) {
    signed(creds, "POST", "/v1/sessions/${enc(sessionId)}/messages", buildJsonObject {
      put("text", text)
      submissionId?.let { put("submission_id", it) }
    })
  }

  /**
   * Sends [text] as [sendMessage] does, then waits up to [waitS] seconds for Hermes' reply (Tasker's
   * "Ask Hermes"); status "working" when it isn't done yet: [waitReply] goes on waiting.
   */
  suspend fun askThread(creds: BridgeCredentials, sessionId: String, text: String, submissionId: String, waitS: Int): ThreadReplyWait =
    GatewayJson.decodeFromString(
      signed(creds, "POST", "/v1/sessions/${enc(sessionId)}/messages", buildJsonObject {
        put("text", text)
        put("submission_id", submissionId)
        put("wait_s", waitS)
      }),
    )

  /** Waits up to [waitS] seconds for the thread's turn to end; with none running, its last reply. */
  suspend fun waitReply(creds: BridgeCredentials, sessionId: String, waitS: Int): ThreadReplyWait =
    GatewayJson.decodeFromString(signed(creds, "GET", "/v1/sessions/${enc(sessionId)}/reply?wait_s=$waitS", null))

  /** Stops a thread's running turn. */
  suspend fun interrupt(creds: BridgeCredentials, sessionId: String) {
    signed(creds, "POST", "/v1/sessions/${enc(sessionId)}/interrupt", null)
  }

  private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

  /** The phones paired as this user, this one included. */
  suspend fun devices(creds: BridgeCredentials): List<PairedDevice> =
    GatewayJson.decodeFromString<DevicesBody>(signed(creds, "GET", "/v1/devices", null)).devices

  /** Unpairs this phone; its keys stop working at once. */
  suspend fun revoke(creds: BridgeCredentials, deviceId: String) {
    signed(creds, "DELETE", "/v1/devices/$deviceId", null)
  }

  /** Unpairs another of the user's phones, signed with the approval key ([sign], called once). */
  suspend fun revokeOther(creds: BridgeCredentials, deviceId: String, sign: (ByteArray) -> ByteArray) {
    approvalRequest(creds, "DELETE", "/v1/devices/${enc(deviceId)}", null, sign)
  }

  /**
   * A single-use invite for another phone, which only the same signed-in user can redeem. The
   * new phone gets an approval key of its own, so this is signed with this one's ([sign]).
   */
  suspend fun invite(creds: BridgeCredentials, sign: (ByteArray) -> ByteArray): DeviceInvite =
    GatewayJson.decodeFromString(approvalRequest(creds, "POST", "/v1/pairing-codes", JsonObject(emptyMap()), sign))

  suspend fun state(creds: BridgeCredentials): UserState =
    GatewayJson.decodeFromString(signed(creds, "GET", "/v1/state", null))

  /** Replaces the state if no other phone wrote since [revision]. */
  suspend fun putState(creds: BridgeCredentials, revision: Long, state: JsonObject): StateWrite {
    val (code, text) = send(creds, "PUT", "/v1/state", buildJsonObject {
      put("revision", revision)
      put("state", state)
    })
    return when (code) {
      in 200..299 -> StateWrite.Saved(GatewayJson.decodeFromString<Revision>(text).revision)
      409 -> StateWrite.Conflict(GatewayJson.decodeFromString(text))
      else -> throw parseError(code, text)
    }
  }

  /**
   * Answers an approval. [sign] signs with the approval key the user just unlocked; it is called
   * once, and the same headers serve a retry after a renewed sign-in (the bridge checks the sign-in
   * before it spends the nonce).
   */
  suspend fun respondApproval(
    creds: BridgeCredentials,
    promptId: String,
    body: JsonObject,
    sign: (ByteArray) -> ByteArray,
  ) {
    approvalPost(creds, "/v1/requests/${enc(promptId)}/respond", body, sign)
  }

  /** POSTs [body] signed with the approval key ([sign], called once); returns the reply. */
  private suspend fun approvalPost(
    creds: BridgeCredentials,
    path: String,
    body: JsonObject,
    sign: (ByteArray) -> ByteArray,
  ): String = approvalRequest(creds, "POST", path, body, sign)

  /** Sends a request signed with the approval key ([sign], called once); returns the reply. */
  private suspend fun approvalRequest(
    creds: BridgeCredentials,
    method: String,
    path: String,
    body: JsonObject?,
    sign: (ByteArray) -> ByteArray,
  ): String = withContext(Dispatchers.IO) {
    val bytes = body?.toString()?.toByteArray() ?: ByteArray(0)
    val headers = authenticator.approvalHeaders(creds.deviceId, method, path, bytes, sign)
    val (code, text) = execute { authorization ->
      Request.Builder()
        .url(creds.bridgeUrl + path)
        .method(method, body?.let { bytes.toRequestBody(JSON) })
        .apply { headers.forEach { (k, v) -> header(k, v) } }
        .apply { authorization?.let { header("Authorization", it) } }
        .build()
    }
    if (code !in 200..299) throw parseError(code, text)
    text
  }

  /** The memory writes Hermes staged for review, oldest first. */
  suspend fun memoryPending(creds: BridgeCredentials): List<MemoryWrite> =
    GatewayJson.decodeFromString<MemoryWrites>(signed(creds, "GET", "/v1/memory/pending", null)).writes

  /** Has Hermes apply a staged memory write, signed with the approval key; returns Hermes' report. */
  suspend fun approveMemory(creds: BridgeCredentials, id: String, sign: (ByteArray) -> ByteArray): String =
    GatewayJson.decodeFromString<MemoryReport>(approvalPost(creds, "/v1/memory/pending/${enc(id)}/approve", JsonObject(emptyMap()), sign)).report

  /**
   * Restores a thread's checkpoint, signed with the approval key the user just unlocked
   * (POST /v1/sessions/{id}/rollback). Returns Hermes' answer: {success, history_removed?, ...}.
   */
  suspend fun restoreCheckpoint(creds: BridgeCredentials, sessionId: String, body: JsonObject, sign: (ByteArray) -> ByteArray): JsonObject =
    GatewayJson.parseToJsonElement(approvalPost(creds, "/v1/sessions/${enc(sessionId)}/rollback", body, sign))
      .let { (it as? JsonObject)?.get("result") as? JsonObject } ?: JsonObject(emptyMap())

  /** Drops a staged memory write. */
  suspend fun rejectMemory(creds: BridgeCredentials, id: String) {
    signed(creds, "POST", "/v1/memory/pending/${enc(id)}/reject", JsonObject(emptyMap()))
  }

  /** Replaces Hermes' SOUL.md with [text]; [base] is the sha256 of the soul it replaces. */
  suspend fun saveSoul(creds: BridgeCredentials, text: String, base: String, sign: (ByteArray) -> ByteArray) {
    approvalRequest(creds, "PUT", "/v1/hermes/soul", buildJsonObject { put("text", text); put("base", base) }, sign)
  }

  /** Rewrites a learned memory entry, or forgets it when [content] is null. */
  suspend fun changeMemory(creds: BridgeCredentials, id: String, content: String?, sign: (ByteArray) -> ByteArray) {
    if (content == null) {
      approvalPost(creds, "/v1/hermes/memory/forget", buildJsonObject { put("id", id) }, sign)
    } else {
      approvalPost(creds, "/v1/hermes/memory/edit", buildJsonObject { put("id", id); put("content", content) }, sign)
    }
  }

  /** Pauses or resumes Hermes' skill curator. */
  suspend fun pauseCurator(creds: BridgeCredentials, paused: Boolean, sign: (ByteArray) -> ByteArray) {
    approvalPost(creds, "/v1/hermes/curator", buildJsonObject { put("paused", paused) }, sign)
  }

  /** Has the bridge's installer make [request] (POST /v1/hermes/install, approval key). */
  suspend fun install(creds: BridgeCredentials, request: io.github.rashkash103.hermes.data.InstallRequest, sign: (ByteArray) -> ByteArray) =
    GatewayJson.decodeFromString<io.github.rashkash103.hermes.data.InstallResult>(approvalPost(creds, "/v1/hermes/install", request.toJson(), sign))

  /** What this user's phones did with their approval keys, newest first. */
  suspend fun audit(creds: BridgeCredentials) =
    GatewayJson.decodeFromString<io.github.rashkash103.hermes.data.AuditBody>(signed(creds, "GET", "/v1/audit", null)).entries

  /** Which installer the bridge uses. */
  suspend fun installer(creds: BridgeCredentials) =
    GatewayJson.decodeFromString<io.github.rashkash103.hermes.data.InstallerInfo>(signed(creds, "GET", "/v1/hermes/installer", null))

  /**
   * Answers a sudo or secret request with its value, signed with the approval key the user just
   * unlocked (POST /v1/requests/{id}/value). The value goes only into this request's body.
   */
  suspend fun provideValue(
    creds: BridgeCredentials,
    requestId: String,
    body: JsonObject,
    sign: (ByteArray) -> ByteArray,
  ) {
    approvalPost(creds, "/v1/requests/${enc(requestId)}/value", body, sign)
  }

  /** Skips a sudo or secret request: an empty value, which grants nothing and needs no biometrics. */
  suspend fun skipValue(creds: BridgeCredentials, requestId: String, sessionId: String) {
    signed(creds, "POST", "/v1/requests/${enc(requestId)}/value", buildJsonObject {
      put("session_id", sessionId)
      put("value", "")
    })
  }

  @Serializable
  private data class DevicesBody(val devices: List<PairedDevice>)

  @Serializable
  private data class Revision(val revision: Long)

  private suspend fun signed(creds: BridgeCredentials, method: String, path: String, json: JsonObject?): String {
    val (code, text) = send(creds, method, path, json)
    if (code !in 200..299) throw parseError(code, text)
    return text
  }

  private suspend fun send(creds: BridgeCredentials, method: String, path: String, json: JsonObject?): Pair<Int, String> =
    withContext(Dispatchers.IO) {
      val bytes = json?.toString()?.toByteArray() ?: ByteArray(0)
      execute { authorization ->
        // Signed afresh on a retry: each signature's nonce is single use.
        val headers = authenticator.headers(creds.deviceId, method, path, bytes)
        Request.Builder()
          .url(creds.bridgeUrl + path)
          .method(method, if (json == null && method in BODILESS) null else bytes.toRequestBody(JSON))
          .apply { headers.forEach { (k, v) -> header(k, v) } }
          .apply { authorization?.let { header("Authorization", it) } }
          .build()
      }
    }

  /** Sends with the sign-in header; if the sign-in is refused, renews it once and retries. */
  private suspend fun execute(build: suspend (authorization: String?) -> Request): Pair<Int, String> {
    var retried = false
    while (true) {
      val request = build(auth.header())
      val (code, text) = client.newCall(request).execute().use { it.code to it.body.string() }
      if (!isSignInRejection(code, errorCode(text))) return code to text
      if (retried) auth.refused()
      if (retried || !auth.rejected()) throw SignInRequiredException()
      retried = true
    }
  }

  private fun errorCode(text: String): String? =
    runCatching { GatewayJson.decodeFromString<ErrorBody>(text).error }.getOrNull()

  private fun parseError(code: Int, text: String): BridgeException {
    val body = runCatching { GatewayJson.decodeFromString<ErrorBody>(text) }.getOrNull()
    return BridgeException(code, body?.error ?: "http_$code", body?.message?.ifEmpty { null } ?: "HTTP $code")
  }

  companion object {
    private val JSON = "application/json".toMediaType()
    private val BODILESS = setOf("GET", "DELETE")
  }
}
