package io.github.rashkash103.hermes.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.rashkash103.hermes.BuildConfig
import io.github.rashkash103.hermes.core.auth.KeystoreSecretBox
import io.github.rashkash103.hermes.core.auth.OidcClient
import io.github.rashkash103.hermes.core.auth.SignInManager
import io.github.rashkash103.hermes.core.bridge.BridgeApi
import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.rpc.GatewayConnection
import io.github.rashkash103.hermes.core.signing.BiometricGate
import io.github.rashkash103.hermes.core.signing.KeystoreSigner
import io.github.rashkash103.hermes.core.signing.RequestAuthenticator
import io.github.rashkash103.hermes.core.signing.RequestSigner
import io.github.rashkash103.hermes.data.Approvals
import io.github.rashkash103.hermes.data.ForegroundReporter
import io.github.rashkash103.hermes.data.Inbox
import io.github.rashkash103.hermes.data.ValueAnswers
import io.github.rashkash103.hermes.push.Notifier
import io.github.rashkash103.hermes.push.PushHandler
import io.github.rashkash103.hermes.push.PushState
import io.github.rashkash103.hermes.push.PushTargets
import io.github.rashkash103.hermes.push.QuestionAnswers
import io.github.rashkash103.hermes.push.RunBoard
import io.github.rashkash103.hermes.push.ThreadActions
import io.github.rashkash103.hermes.data.InboxRemote
import io.github.rashkash103.hermes.data.ConnectionGateway
import io.github.rashkash103.hermes.data.FolderRepository
import io.github.rashkash103.hermes.data.Gateway
import io.github.rashkash103.hermes.data.GlobalEvents
import io.github.rashkash103.hermes.data.SettingsStore
import io.github.rashkash103.hermes.data.SettingsSync
import io.github.rashkash103.hermes.data.StateRemote
import io.github.rashkash103.hermes.data.ThreadListRepository
import io.github.rashkash103.hermes.data.ThreadRepository
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient

/** Scope for work that outlives a screen, such as the gateway connection. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AppScope

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
  @Provides
  @Singleton
  @AppScope
  fun appScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  @Provides
  @Singleton
  fun clientCertificate(@ApplicationContext context: Context) = io.github.rashkash103.hermes.core.bridge.ClientCertificate(context)

  @Provides
  @Singleton
  fun okHttp(certificate: io.github.rashkash103.hermes.core.bridge.ClientCertificate): OkHttpClient = OkHttpClient.Builder()
    .apply {
      // Offers the client certificate, if one was chosen, to a reverse proxy that asks for it.
      val trust = io.github.rashkash103.hermes.core.bridge.ClientCertificate.systemTrust()
      sslSocketFactory(io.github.rashkash103.hermes.core.bridge.ClientCertificate.socketFactory(certificate.keyManager, trust), trust)
    }
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .writeTimeout(30, TimeUnit.SECONDS)
    .build()

  @Provides
  @Singleton
  fun oidc(client: OkHttpClient) = OidcClient(client)

  @Provides
  @Singleton
  fun signIn(settings: SettingsStore, oidc: OidcClient) = SignInManager(settings, KeystoreSecretBox(), oidc)

  @Provides
  @Singleton
  fun signer(): RequestSigner = KeystoreSigner()

  @Provides
  @Singleton
  fun authenticator(signer: RequestSigner) = RequestAuthenticator(signer)

  @Provides
  @Singleton
  fun bridgeApi(client: OkHttpClient, signer: RequestSigner, authenticator: RequestAuthenticator, signIn: SignInManager) =
    BridgeApi(client, signer, authenticator, signIn)

  @Provides
  @Singleton
  fun settings(@ApplicationContext context: Context) = SettingsStore(context)

  @Provides
  @Singleton
  fun connection(
    client: OkHttpClient,
    settings: SettingsStore,
    authenticator: RequestAuthenticator,
    signIn: SignInManager,
    @AppScope scope: CoroutineScope,
    push: PushState,
  ) = GatewayConnection(
    // WebSocket reads have no timeout: the gateway is quiet between turns and the
    // app's own gateway.ping heartbeat detects dead sockets.
    client = client.newBuilder().readTimeout(0, TimeUnit.SECONDS).build(),
    credentials = { settings.currentCredentials() },
    authenticator = authenticator,
    auth = signIn,
    scope = scope,
    appVersion = BuildConfig.VERSION_NAME,
    status = push,
  )

  @Provides
  @Singleton
  fun gateway(connection: GatewayConnection): Gateway = ConnectionGateway(connection)

  @Provides
  @Singleton
  fun admin(gateway: Gateway) = io.github.rashkash103.hermes.data.AdminRepository(gateway)

  @Provides
  @Singleton
  fun mcpSignIn(gateway: Gateway) = io.github.rashkash103.hermes.data.McpSignIn(gateway)

  @Provides
  @Singleton
  fun phoneLocation(@ApplicationContext context: Context) = io.github.rashkash103.hermes.data.PhoneLocation(context)

  @Provides
  @Singleton
  fun phoneAbilities(
    @ApplicationContext context: Context,
    location: io.github.rashkash103.hermes.data.PhoneLocation,
    arrivals: io.github.rashkash103.hermes.data.ArrivalStore,
    tasker: io.github.rashkash103.hermes.data.TaskerRunner,
  ) =
    io.github.rashkash103.hermes.data.PhoneAbilities(
      context, location, places = { arrivals.items.value },
      appVisible = {
        val info = android.app.ActivityManager.RunningAppProcessInfo()
        android.app.ActivityManager.getMyMemoryState(info)
        info.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
      },
      tasker = tasker,
    )

  @Provides
  @Singleton
  fun taskerRunner(@ApplicationContext context: Context, settings: SettingsStore) =
    io.github.rashkash103.hermes.data.TaskerRunner(context) { settings.taskerTasks.first() }

  /** The key "Message Hermes" actions are signed with: 32 random bytes in the app's own storage. */
  @Provides
  @Singleton
  fun taskerSigner(@ApplicationContext context: Context) = io.github.rashkash103.hermes.data.TaskerSigner {
    val file = java.io.File(context.noBackupFilesDir, "tasker-signing.key")
    synchronized(this) {
      if (file.length() != 32L) {
        file.writeBytes(ByteArray(32).also(java.security.SecureRandom()::nextBytes))
      }
      file.readBytes()
    }
  }

  @Provides
  @Singleton
  fun phoneTools(gateway: Gateway, settings: SettingsStore, abilities: io.github.rashkash103.hermes.data.PhoneAbilities, @AppScope scope: CoroutineScope) =
    io.github.rashkash103.hermes.data.PhoneTools(gateway, scope, { s -> settings.abilityMode(s).first() }) { a, p -> abilities.run(a, p, background = false) }

  @Provides
  @Singleton
  fun phoneDevice(@ApplicationContext context: Context, gateway: Gateway, settings: SettingsStore, @AppScope scope: CoroutineScope) =
    io.github.rashkash103.hermes.data.PhoneDevice(
      gateway = gateway,
      scope = scope,
      mode = settings.deviceMode,
      deviceId = settings::phoneDeviceId,
      shell = io.github.rashkash103.hermes.data.PhoneShell(
        bash = java.io.File(context.applicationInfo.nativeLibraryDir, "libbash.so"),
        home = java.io.File(context.filesDir, "device"),
        temp = java.io.File(context.cacheDir, "device-tmp"),
      ),
      facts = io.github.rashkash103.hermes.data.PhoneFacts(
        osVersion = "Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), ${android.os.Build.MODEL}",
        arch = when (android.os.Build.SUPPORTED_ABIS.firstOrNull()) {
          "arm64-v8a" -> "aarch64"
          "x86_64" -> "x86_64"
          else -> android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
        },
        hostname = android.os.Build.MODEL,
        appVersion = BuildConfig.VERSION_NAME,
      ),
    )

  @Provides
  @Singleton
  fun desktop(gateway: Gateway) = io.github.rashkash103.hermes.data.DesktopRepository(gateway)

  @Provides
  @Singleton
  fun globalEvents(gateway: Gateway, @AppScope scope: CoroutineScope, settings: SettingsStore) = GlobalEvents(gateway, scope, settings)

  @Provides
  @Singleton
  fun inbox(bridge: BridgeApi, settings: SettingsStore, gateway: Gateway, @AppScope scope: CoroutineScope) = Inbox(
    remote = object : InboxRemote {
      override suspend fun inbox(creds: BridgeCredentials) = bridge.inbox(creds)
      override suspend fun request(creds: BridgeCredentials, id: String) = bridge.request(creds, id)
    },
    credentials = { settings.currentCredentials() },
    gateway = gateway,
    scope = scope,
  )

  @Provides
  @Singleton
  fun foregroundReporter(bridge: BridgeApi, settings: SettingsStore, @AppScope scope: CoroutineScope) =
    ForegroundReporter(send = { id -> settings.currentCredentials()?.let { bridge.setForeground(it, id) } }, scope = scope)

  @Provides
  @Singleton
  fun pushState(@ApplicationContext context: Context) = PushState(context)

  @Provides
  @Singleton
  fun notifier(@ApplicationContext context: Context, push: PushState) = Notifier(context, push)

  @Provides
  @Singleton
  fun appUpdater(@ApplicationContext context: Context, client: OkHttpClient) =
    io.github.rashkash103.hermes.update.AppUpdater(
      context,
      // GitHub, not the bridge: none of the bridge's client certificate or sign-in.
      OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build(),
      BuildConfig.VERSION_NAME,
      BuildConfig.FLAVOR,
    )

  @Provides
  @Singleton
  fun updateCenter(
    updater: io.github.rashkash103.hermes.update.AppUpdater,
    bridge: BridgeApi,
    settings: SettingsStore,
    @AppScope scope: CoroutineScope,
  ) = io.github.rashkash103.hermes.update.UpdateCenter(updater.takeIf { BuildConfig.UPDATES }, bridge, settings, scope, BuildConfig.VERSION_NAME)

  @Provides
  @Singleton
  fun pushHandler(
    @ApplicationContext context: Context,
    bridge: BridgeApi,
    settings: SettingsStore,
    notifier: Notifier,
    foreground: ForegroundReporter,
    connection: GatewayConnection,
  ) =
    PushHandler(
      credentials = { settings.currentCredentials() },
      request = bridge::request,
      board = notifier,
      summary = bridge::summary,
      pinnedTrackers = { c -> io.github.rashkash103.hermes.data.ProgressRepository.pinsOf(bridge.state(c).state).map { it.ref }.toSet() },
      tracker = bridge::progress,
      afterPush = { io.github.rashkash103.hermes.widget.WidgetRefresh.now(context) },
      onScreen = foreground::isShown,
      mainSessionId = { settings.mainSessionId.first() },
      phoneAsk = { id -> io.github.rashkash103.hermes.push.PhoneAskWorker.enqueue(context, id) },
      bridgeSaid = { up ->
        connection.bridgeSaid(up)
        io.github.rashkash103.hermes.update.UpdateNotices.hermesSaid(context, up)
      },
    )

  @Provides
  fun runBoard(notifier: Notifier): RunBoard = notifier

  @Provides
  @Singleton
  fun threadActions(bridge: BridgeApi, settings: SettingsStore) =
    ThreadActions(credentials = { settings.currentCredentials() }, send = bridge::sendMessage, interrupt = bridge::interrupt)

  @Provides
  @Singleton
  fun questionAnswers(bridge: BridgeApi, settings: SettingsStore) =
    QuestionAnswers(credentials = { settings.currentCredentials() }, send = bridge::answer)

  @Provides
  @Singleton
  fun pushTargets(bridge: BridgeApi, settings: SettingsStore, push: PushState) =
    PushTargets(credentials = { settings.currentCredentials() }, setPush = { c, body -> bridge.setPush(c, body) }, ready = { push.ready = it })

  @Provides
  @Singleton
  fun biometricGate() = BiometricGate()

  @Provides
  @Singleton
  fun approvals(settings: SettingsStore, signer: RequestSigner, gate: BiometricGate, bridge: BridgeApi) = Approvals(
    credentials = { settings.currentCredentials() },
    newSignature = { (signer as KeystoreSigner).approvalSignature() },
    unlock = gate::unlock,
    send = bridge::respondApproval,
  )

  @Provides
  @Singleton
  fun memoryReview(
    settings: SettingsStore,
    signer: RequestSigner,
    gate: BiometricGate,
    bridge: BridgeApi,
    gateway: Gateway,
    @AppScope scope: CoroutineScope,
  ) = io.github.rashkash103.hermes.data.MemoryReview(
    remote = object : io.github.rashkash103.hermes.data.MemoryRemote {
      override suspend fun memoryPending(creds: BridgeCredentials) = bridge.memoryPending(creds)
      override suspend fun approveMemory(creds: BridgeCredentials, id: String, sign: (ByteArray) -> ByteArray) = bridge.approveMemory(creds, id, sign)
      override suspend fun rejectMemory(creds: BridgeCredentials, id: String) = bridge.rejectMemory(creds, id)
    },
    credentials = { settings.currentCredentials() },
    newSignature = { (signer as KeystoreSigner).approvalSignature() },
    unlock = gate::unlock,
    gateway = gateway,
    scope = scope,
  )

  @Provides
  @Singleton
  fun adminEdits(settings: SettingsStore, signer: RequestSigner, gate: BiometricGate, bridge: BridgeApi) =
    io.github.rashkash103.hermes.data.AdminEdits(
      remote = object : io.github.rashkash103.hermes.data.AdminRemote {
        override suspend fun saveSoul(creds: BridgeCredentials, text: String, base: String, sign: (ByteArray) -> ByteArray) =
          bridge.saveSoul(creds, text, base, sign)
        override suspend fun changeMemory(creds: BridgeCredentials, id: String, content: String?, sign: (ByteArray) -> ByteArray) =
          bridge.changeMemory(creds, id, content, sign)
        override suspend fun pauseCurator(creds: BridgeCredentials, paused: Boolean, sign: (ByteArray) -> ByteArray) =
          bridge.pauseCurator(creds, paused, sign)
        override suspend fun install(creds: BridgeCredentials, request: io.github.rashkash103.hermes.data.InstallRequest, sign: (ByteArray) -> ByteArray) =
          bridge.install(creds, request, sign)
        override suspend fun installer(creds: BridgeCredentials) = bridge.installer(creds)
        override suspend fun audit(creds: BridgeCredentials) = bridge.audit(creds)
      },
      credentials = { settings.currentCredentials() },
      newSignature = { (signer as KeystoreSigner).approvalSignature() },
      unlock = gate::unlock,
    )

  @Provides
  @Singleton
  fun outbox(@ApplicationContext context: Context) = io.github.rashkash103.hermes.data.Outbox(
    file = java.io.File(context.filesDir, "outbox.json"),
    schedule = { io.github.rashkash103.hermes.capture.OutboxWorker.schedule(context) },
  )

  @Provides
  @Singleton
  fun arrivals(@ApplicationContext context: Context) = io.github.rashkash103.hermes.data.ArrivalStore(
    file = java.io.File(context.filesDir, "arrivals.json"),
    onChange = { io.github.rashkash103.hermes.arrival.ArrivalAlerts.sync(context, it) },
  )

  @Provides
  @Singleton
  fun fileReader(@ApplicationContext context: Context): io.github.rashkash103.hermes.data.FileReader =
    io.github.rashkash103.hermes.data.AndroidFileReader(context.contentResolver)

  @Provides
  @Singleton
  fun valueAnswers(settings: SettingsStore, signer: RequestSigner, gate: BiometricGate, bridge: BridgeApi) = ValueAnswers(
    credentials = { settings.currentCredentials() },
    newSignature = { (signer as KeystoreSigner).approvalSignature() },
    unlock = gate::unlock,
    send = bridge::provideValue,
    skip = bridge::skipValue,
  )

  @Provides
  @Singleton
  fun checkpointRestorer(settings: SettingsStore, signer: RequestSigner, gate: BiometricGate, bridge: BridgeApi) =
    io.github.rashkash103.hermes.data.CheckpointRestorer(
      credentials = { settings.currentCredentials() },
      newSignature = { (signer as KeystoreSigner).approvalSignature() },
      unlock = gate::unlock,
      send = bridge::restoreCheckpoint,
    )

  @Provides
  @Singleton
  fun approvalKey(settings: SettingsStore, signer: RequestSigner, gate: BiometricGate) =
    io.github.rashkash103.hermes.data.ApprovalKey(
      credentials = { settings.currentCredentials() },
      newSignature = { (signer as KeystoreSigner).approvalSignature() },
      unlock = gate::unlock,
    )

  @Provides
  @Singleton
  fun starredModels(settings: SettingsStore, bridge: BridgeApi, @ApplicationContext context: Context) =
    io.github.rashkash103.hermes.data.StarredModels(
      remote = {
        settings.currentCredentials()?.let { creds ->
          object : io.github.rashkash103.hermes.data.StateRemote {
            override suspend fun get() = bridge.state(creds)

            override suspend fun put(revision: Long, state: JsonObject) = bridge.putState(creds, revision, state)
          }
        }
      },
      cache = io.github.rashkash103.hermes.data.FilePinCache(java.io.File(context.filesDir, "starred")),
    )

  @Provides
  @Singleton
  fun liveArtifacts(gateway: Gateway) = io.github.rashkash103.hermes.data.LiveArtifacts(gateway)

  @Provides
  @Singleton
  fun dashboardForms(
    gateway: Gateway,
    bridge: BridgeApi,
    settings: SettingsStore,
    @AppScope scope: CoroutineScope,
    @ApplicationContext context: Context,
    foreground: ForegroundReporter,
  ) =
    io.github.rashkash103.hermes.data.DashboardForms(gateway, scope, formThreads(context), foreground) { sessionId, text, submissionId ->
      val creds = settings.currentCredentials() ?: throw java.io.IOException("Not paired.")
      bridge.sendMessage(creds, sessionId, text, submissionId)
    }

  @Provides
  @Singleton
  fun artifactImages(gateway: Gateway, @ApplicationContext context: Context) =
    io.github.rashkash103.hermes.data.ArtifactImages(gateway, java.io.File(context.cacheDir, "artifact-images"))

  @Provides
  @Singleton
  fun pullRequests(gateway: Gateway) = io.github.rashkash103.hermes.data.PullRequests(gateway)

  @Provides
  @Singleton
  fun progress(settings: SettingsStore, bridge: BridgeApi, gateway: Gateway, notifier: Notifier, @AppScope scope: CoroutineScope) =
    io.github.rashkash103.hermes.data.ProgressRepository(
      gateway = gateway,
      onPinned = { ref, t -> if (t == null) notifier.clearProgress(ref) else notifier.progress(t) },
      remote = {
        settings.currentCredentials()?.let { creds ->
          object : StateRemote {
            override suspend fun get() = bridge.state(creds)

            override suspend fun put(revision: Long, state: JsonObject) = bridge.putState(creds, revision, state)
          }
        }
      },
    ).also { it.followPinned(scope) }

  @Provides
  @Singleton
  fun pins(settings: SettingsStore, bridge: BridgeApi, gateway: Gateway, live: io.github.rashkash103.hermes.data.LiveArtifacts, @ApplicationContext context: Context) =
    io.github.rashkash103.hermes.data.PinRepository(
      remote = {
        settings.currentCredentials()?.let { creds ->
          object : StateRemote {
            override suspend fun get() = bridge.state(creds)

            override suspend fun put(revision: Long, state: JsonObject) = bridge.putState(creds, revision, state)
          }
        }
      },
      gateway = gateway,
      cache = io.github.rashkash103.hermes.data.FilePinCache(java.io.File(context.filesDir, "pins")),
      live = live,
    )

  @Provides
  @Singleton
  fun settingsSync(settings: SettingsStore, bridge: BridgeApi, @AppScope scope: CoroutineScope) =
    SettingsSync(settings, scope) {
      settings.currentCredentials()?.let { creds ->
        object : StateRemote {
          override suspend fun get() = bridge.state(creds)

          override suspend fun put(revision: Long, state: JsonObject) = bridge.putState(creds, revision, state)
        }
      }
    }

  @Provides
  @Singleton
  fun folders(gateway: Gateway) = FolderRepository(gateway)

  @Provides
  @Singleton
  fun threadList(
    gateway: Gateway,
    settings: SettingsStore,
    bridge: BridgeApi,
    cache: io.github.rashkash103.hermes.data.ThreadCache,
    temporaries: io.github.rashkash103.hermes.data.TemporaryThreads,
  ) =
    ThreadListRepository(gateway, cache, temporaries = temporaries) {
      settings.currentCredentials()?.let { bridge.main(it)?.sessionId }?.also { settings.setMainSession(it) }
    }

  @Provides
  @Singleton
  fun temporaryThreads() = io.github.rashkash103.hermes.data.TemporaryThreads()

  @Provides
  @Singleton
  fun threadCache(@ApplicationContext context: Context) =
    io.github.rashkash103.hermes.data.ThreadCache(java.io.File(context.filesDir, "threads"))

  @Provides
  @Singleton
  fun threads(
    gateway: Gateway,
    settings: SettingsStore,
    bridge: BridgeApi,
    cache: io.github.rashkash103.hermes.data.ThreadCache,
    @AppScope scope: CoroutineScope,
    temporaries: io.github.rashkash103.hermes.data.TemporaryThreads,
  ) =
    ThreadRepository(gateway, scope, cache, temporaries) { sessionId ->
      settings.setLastSession(sessionId)
      settings.currentCredentials()?.let { creds ->
        scope.launch {
          // Best effort: it only tunes push, which is not wired up until M3.
          try {
            bridge.setForeground(creds, sessionId)
          } catch (_: Exception) {
          }
        }
      }
    }

  /** Thread ids only, per artifact id: no titles or text. */
  private fun formThreads(context: Context) = object : io.github.rashkash103.hermes.data.FormThreads {
    private val prefs = context.getSharedPreferences("form-threads", Context.MODE_PRIVATE)

    override fun get(artifactId: String): String? = prefs.getString(artifactId, null)

    override fun put(artifactId: String, sessionId: String) {
      if (prefs.getString(artifactId, null) != sessionId) prefs.edit().putString(artifactId, sessionId).apply()
    }
  }
}
