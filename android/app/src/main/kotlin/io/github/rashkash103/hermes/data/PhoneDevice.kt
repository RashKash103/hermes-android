package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.ServerRequest
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * This phone as Hermes' device (docs/device.md). With the setting on, the app declares the phone
 * on every connection, and Hermes' terminal and file tools can then run commands here: each call
 * asks [PhoneDevice] first (device.authorize), which grants it, once or for the chat, after the
 * user's Allow with biometrics, or at once in Always mode. A device.exec runs only with a grant
 * this phone minted and still holds, in the app's own storage, with the bundled bash.
 */
enum class DeviceMode(val wire: String) {
  Off("off"), Ask("ask"), Always("always");

  companion object {
    fun of(wire: String?) = entries.firstOrNull { it.wire == wire } ?: Off
  }
}

/** What the phone tells Hermes about itself. */
data class PhoneFacts(
  val osVersion: String,
  val arch: String,
  val hostname: String,
  val appVersion: String,
)

/** One tool call waiting on the user's Allow. */
data class DeviceAsk(
  val requestId: String,
  val sessionId: String?,
  val tool: String,
  val summary: String,
  val detail: String,
)

enum class DeviceDecision { Once, Chat, Deny }

/** The output of one script, its tail kept past [PhoneShell.MAX_OUTPUT] bytes. */
data class ExecResult(val output: String, val exitCode: Int, val truncated: Boolean)

/** Runs scripts with the bundled bash, home and temp in the app's own storage. */
class PhoneShell(private val bash: File?, val home: File, val temp: File) {
  val available: Boolean get() = bash?.canExecute() == true
  private val running = ConcurrentHashMap<String, Process>()

  /** Runs [command] as `bash -c` (`-l` for [login]) and waits up to [timeoutS] seconds. */
  suspend fun run(execId: String, command: String, cwd: String?, stdin: String?, login: Boolean, timeoutS: Int): ExecResult =
    withContext(Dispatchers.IO) {
      val shell = bash?.takeIf { it.canExecute() } ?: return@withContext ExecResult("bash isn't installed on this phone.", 127, false)
      home.mkdirs()
      temp.mkdirs()
      val dir = cwd?.let(::File)?.takeIf { it.isDirectory } ?: home
      val args = buildList {
        add(shell.path)
        if (login) add("-l")
        add("-c")
        add(command)
      }
      val process = ProcessBuilder(args).directory(dir).redirectErrorStream(true).apply {
        environment().apply {
          clear()
          put("HOME", home.path)
          put("TMPDIR", temp.path)
          put("PATH", "${File(home, "bin").path}:/system/bin:/system/xbin")
          put("SHELL", shell.path)
          put("LANG", "C.UTF-8")
          put("TERM", "dumb")
          put("USER", USERNAME)
          // Marks this script's processes, which inherit it, so a stop finds them all (killTree).
          put(MARK, execId)
        }
      }.start()
      running[execId] = process
      try {
        val out = TailBuffer(MAX_OUTPUT)
        val reader = Thread {
          runCatching {
            process.inputStream.use { input ->
              val buf = ByteArray(8192)
              while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
              }
            }
          }
        }.apply { start() }
        runCatching {
          process.outputStream.use { if (stdin != null) it.write(stdin.toByteArray()) }
        }
        val finished = runInterruptible { process.waitFor(timeoutS.toLong(), TimeUnit.SECONDS) }
        if (!finished) killTree(execId, process)
        runInterruptible { reader.join(2_000) }
        val code = when {
          !finished -> 124
          else -> process.exitValue()
        }
        val note = if (finished) "" else "\n[Stopped after ${timeoutS}s.]"
        ExecResult(out.text() + note, code, out.dropped)
      } finally {
        running.remove(execId)
        if (process.isAlive) killTree(execId, process)
      }
    }

  /** Stops a running script and what it started: true if it was running. */
  fun cancel(execId: String): Boolean {
    val process = running[execId] ?: return false
    killTree(execId, process)
    return true
  }

  /** Stops the script and everything it started: each process of this app's that carries its mark, and what those started. */
  private fun killTree(execId: String, process: Process) {
    val mark = "$MARK=$execId".toByteArray()
    val procs = File("/proc").listFiles().orEmpty().mapNotNull { f ->
      val pid = f.name.toIntOrNull() ?: return@mapNotNull null
      val stat = runCatching { File(f, "stat").readText() }.getOrNull() ?: return@mapNotNull null
      val ppid = stat.substringAfterLast(')').trim().split(' ').getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
      val env = runCatching { File(f, "environ").readBytes() }.getOrNull() ?: ByteArray(0)
      Triple(pid, ppid, env.split0().any { it.contentEquals(mark) })
    }
    val found = procs.filter { it.third }.map { it.first }.toMutableSet()
    // A child that cleared its environment is still found as a descendant.
    var frontier = found.toList()
    while (frontier.isNotEmpty()) {
      frontier = procs.filter { it.second in frontier && it.first !in found }.map { it.first }
      found += frontier
    }
    found.forEach { runCatching { android.os.Process.sendSignal(it, SIGKILL) } }
    process.destroyForcibly()
  }

  private fun ByteArray.split0(): List<ByteArray> {
    val parts = mutableListOf<ByteArray>()
    var from = 0
    for (i in indices) {
      if (this[i] == 0.toByte()) {
        parts += copyOfRange(from, i)
        from = i + 1
      }
    }
    if (from < size) parts += copyOfRange(from, size)
    return parts
  }

  companion object {
    const val MAX_OUTPUT = 1 shl 20
    const val USERNAME = "hermes"
    const val VERSION = "bash 5.2.37 (bundled)"
    private const val SIGKILL = 9
    private const val MARK = "HERMES_PHONE_EXEC"
  }
}

/** Keeps the last [max] bytes written. */
internal class TailBuffer(private val max: Int) {
  private val bytes = ByteArrayOutputStream()
  var dropped = false
    private set

  @Synchronized
  fun write(b: ByteArray, off: Int, len: Int) {
    bytes.write(b, off, len)
    if (bytes.size() > max * 2) trim()
  }

  @Synchronized
  fun text(): String {
    trim()
    return bytes.toByteArray().decodeToString()
  }

  private fun trim() {
    if (bytes.size() <= max) return
    val all = bytes.toByteArray()
    bytes.reset()
    bytes.write(all, all.size - max, max)
    dropped = true
  }
}

/** The grants this phone minted: only these let Hermes run anything here. */
class GrantBook(private val now: () -> Long = System::currentTimeMillis) {
  private data class Grant(val sessionId: String?, val until: Long)

  private val grants = ConcurrentHashMap<String, Grant>()
  private val random = SecureRandom()

  fun mint(sessionId: String?, lasts: Duration): String {
    val bytes = ByteArray(24).also(random::nextBytes)
    val id = bytes.joinToString("") { "%02x".format(it) }
    grants[id] = Grant(sessionId, now() + lasts.inWholeMilliseconds)
    return id
  }

  /** Whether [grant] is one of ours, unexpired, for this chat. */
  fun holds(grant: String, sessionId: String?): Boolean {
    val g = grants[grant] ?: return false
    if (now() > g.until) {
      grants.remove(grant)
      return false
    }
    return g.sessionId == null || g.sessionId == sessionId
  }

  fun release(grant: String): Boolean = grants.remove(grant) != null

  fun clear() = grants.clear()
}

/** Answers Hermes' device.* requests for this phone. */
class PhoneDevice(
  private val gateway: Gateway,
  private val scope: CoroutineScope,
  private val mode: Flow<DeviceMode>,
  private val deviceId: suspend () -> String,
  private val shell: PhoneShell,
  private val facts: PhoneFacts,
  private val grants: GrantBook = GrantBook(),
) {
  private val _asks = MutableStateFlow<List<DeviceAsk>>(emptyList())

  /** Tool calls waiting on the user's Allow, oldest first. */
  val asks: StateFlow<List<DeviceAsk>> = _asks.asStateFlow()
  private val waiting = ConcurrentHashMap<String, ServerRequest>()
  private val execs = ConcurrentHashMap<String, Job>()

  init {
    scope.launch {
      // Declared on every connection, and again whenever the setting changes.
      combine(gateway.connectedCount, mode.distinctUntilChanged()) { _, m -> m }.collect { m ->
        if (m == DeviceMode.Off) {
          grants.clear()
          dropAsks()
        }
        runCatching { gateway.call("client.capabilities", buildJsonObject { putJsonObject("device") { describe(m) } }) }
      }
    }
    scope.launch { gateway.serverRequests.collect { if (it.method.startsWith("device.")) handle(it) } }
    // A new socket: Hermes asks again on it, and answers on the old one go nowhere.
    scope.launch {
      gateway.connectedCount.collect {
        waiting.clear()
        _asks.value = emptyList()
      }
    }
  }

  private suspend fun kotlinx.serialization.json.JsonObjectBuilder.describe(m: DeviceMode) {
    put("device_id", deviceId())
    put("mode", m.wire)
    if (m == DeviceMode.Off) return
    put("os", "linux")
    put("os_version", facts.osVersion)
    put("arch", facts.arch)
    put("hostname", facts.hostname)
    put("username", PhoneShell.USERNAME)
    put("home", shell.home.path)
    put("shell", PhoneShell.VERSION)
    put("shell_available", shell.available)
    put("cwd", shell.home.path)
    put("temp_dir", shell.temp.path)
    put("app_version", facts.appVersion)
  }

  private suspend fun handle(r: ServerRequest) {
    val m = mode.first()
    if (m == DeviceMode.Off || r.params.str("device_id") != deviceId()) {
      gateway.refuse(r, NOT_THIS_DEVICE, "This phone isn't Hermes' device.")
      return
    }
    when (r.method) {
      "device.authorize" -> {
        if (m == DeviceMode.Always) {
          gateway.respond(r, granted(r.sessionId, DeviceDecision.Chat))
          return
        }
        waiting[r.id] = r
        _asks.update {
          it + DeviceAsk(r.id, r.sessionId, r.params.str("tool").orEmpty(), r.params.str("summary").orEmpty(), r.params.str("detail").orEmpty())
        }
      }
      "device.exec" -> {
        val grant = r.params.str("grant").orEmpty()
        val execId = r.params.str("exec_id").orEmpty()
        if (!grants.holds(grant, r.sessionId) || execId.isEmpty()) {
          gateway.refuse(r, NO_GRANT, "This phone didn't allow that.")
          return
        }
        execs[execId] = scope.launch {
          try {
            val res = shell.run(
              execId, r.params.str("command").orEmpty(), r.params.str("cwd"), r.params.str("stdin"),
              r.params["login"]?.jsonPrimitive?.booleanOrNull == true,
              (r.params["timeout_s"]?.jsonPrimitive?.intOrNull ?: 180).coerceIn(1, 86_400),
            )
            gateway.respond(
              r,
              buildJsonObject {
                put("output", res.output)
                put("exit_code", res.exitCode)
                put("truncated", res.truncated)
              },
            )
          } finally {
            execs.remove(execId)
          }
        }
      }
      "device.cancel" -> {
        val execId = r.params.str("exec_id").orEmpty()
        gateway.respond(r, buildJsonObject { put("cancelled", shell.cancel(execId)) })
      }
      "device.release" -> gateway.respond(r, buildJsonObject { put("released", grants.release(r.params.str("grant").orEmpty())) })
      else -> gateway.decline(r)
    }
  }

  /** The user's answer to [ask]; Allow has passed biometrics already. */
  fun decide(ask: DeviceAsk, decision: DeviceDecision) {
    _asks.update { list -> list.filterNot { it.requestId == ask.requestId } }
    val r = waiting.remove(ask.requestId) ?: return
    gateway.respond(r, granted(r.sessionId, decision))
  }

  private fun granted(sessionId: String?, decision: DeviceDecision): JsonObject = buildJsonObject {
    when (decision) {
      DeviceDecision.Deny -> {
        put("denied", true)
        put("reason", "Declined on the phone.")
      }
      DeviceDecision.Once -> {
        put("grant", grants.mint(sessionId, ONCE))
        put("scope", "once")
      }
      DeviceDecision.Chat -> {
        put("grant", grants.mint(sessionId, CHAT))
        put("scope", "session")
        put("expires_in_s", CHAT.inWholeSeconds)
      }
    }
  }

  private fun dropAsks() {
    _asks.value.forEach { ask -> waiting.remove(ask.requestId)?.let { gateway.respond(it, granted(it.sessionId, DeviceDecision.Deny)) } }
    _asks.value = emptyList()
  }

  private fun JsonObject.str(key: String): String? = (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content

  companion object {
    const val NO_GRANT = 4403
    const val NOT_THIS_DEVICE = 4404
    val ONCE = 30.minutes
    val CHAT = 12.hours
  }
}
