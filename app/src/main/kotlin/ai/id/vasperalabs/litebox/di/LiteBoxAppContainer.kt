package ai.id.vasperalabs.litebox.di

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.cash.sqldelight.db.SqlDriver
import coil3.ImageLoader
import ai.id.vasperalabs.litebox.BuildConfig
import ai.id.vasperalabs.litebox.core.database.BlockListRepository
import ai.id.vasperalabs.litebox.core.database.DatabaseFactory
import ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository
import ai.id.vasperalabs.litebox.core.database.FeedRepository
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.SandboxActivityRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.database.SslOverrideRepositoryStore
import ai.id.vasperalabs.litebox.core.database.UserAgentPresetRepository
import ai.id.vasperalabs.litebox.core.database.blocker.ContentBlockerDatabase
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.database.prefs.PrefsDatabase
import ai.id.vasperalabs.litebox.core.model.BundledUserAgentItem
import ai.id.vasperalabs.litebox.core.model.BundledUserAgentsConfig
import ai.id.vasperalabs.litebox.core.model.ContentBlockerConfig
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxReapTrigger
import ai.id.vasperalabs.litebox.core.network.DynamicSandboxProxySelector
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.core.network.NetworkClientProvider
import ai.id.vasperalabs.litebox.core.network.OAuthHostsMatcher
import ai.id.vasperalabs.litebox.core.network.OkHttpFetcher
import ai.id.vasperalabs.litebox.core.network.TlsProxySocketFactory
import ai.id.vasperalabs.litebox.core.prefs.AppPreferences
import ai.id.vasperalabs.litebox.core.prefs.LegacyPrefsFallback
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.prefs.SharedPreferencesLegacyFallback
import ai.id.vasperalabs.litebox.core.prefs.StorageV2Migrator
import ai.id.vasperalabs.litebox.core.rustbridge.ProcessGuard
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.core.ui.icons.LiteBoxImageLoaderFactory
import ai.id.vasperalabs.litebox.core.webview.DomainContainmentPolicyEvaluator
import ai.id.vasperalabs.litebox.core.webview.IncognitoDataCleaner
import ai.id.vasperalabs.litebox.core.domain.userscripts.UserScriptDiskStore
import ai.id.vasperalabs.litebox.feature.shortcuts.AppShortcutsHelper
import ai.id.vasperalabs.litebox.feature.shortcuts.ShortcutIconGenerator
import ai.id.vasperalabs.litebox.routing.AndroidActivityLauncher
import ai.id.vasperalabs.litebox.routing.MultiWindowRouter
import ai.id.vasperalabs.litebox.routing.SandboxActiveDownloadTracker
import ai.id.vasperalabs.litebox.routing.SandboxAuthSessionManager
import ai.id.vasperalabs.litebox.routing.SandboxIdleReaper
import ai.id.vasperalabs.litebox.routing.SandboxProcessController
import ai.id.vasperalabs.litebox.routing.SandboxProxyController
import ai.id.vasperalabs.litebox.routing.StartupPolicySnapshot
import ai.id.vasperalabs.litebox.routing.StartupPolicySnapshotStore
import ai.id.vasperalabs.litebox.workers.AndroidFeedNotificationPresenter
import ai.id.vasperalabs.litebox.workers.AppUpgradeCoordinator
import ai.id.vasperalabs.litebox.workers.AssetDownloadCoordinator
import ai.id.vasperalabs.litebox.workers.BlockerEngineBridge
import ai.id.vasperalabs.litebox.workers.ChecksumVerifier
import ai.id.vasperalabs.litebox.workers.ContentBlockerSyncCoordinator
import ai.id.vasperalabs.litebox.workers.EndpointUserAgentResolver
import ai.id.vasperalabs.litebox.workers.FeedParserBridge
import ai.id.vasperalabs.litebox.workers.FeedSyncCoordinator
import ai.id.vasperalabs.litebox.workers.SyncOutcome
import ai.id.vasperalabs.litebox.workers.UserAgentSyncCoordinator
import ai.id.vasperalabs.litebox.workers.WorkScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import uniffi.litebox_core.FeedArticleItem
import uniffi.litebox_core.ParsedHostsResult
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Process-scoped manual dependency container for non-`:phoenix` LiteBox processes.
 *
 * All heavy handles (`SqlDriver`, `OkHttpClient`, matchers, coordinators, `WorkScheduler`) remain
 * `lazy(LazyThreadSafetyMode.SYNCHRONIZED)` so sandboxed WebView processes open only what they touch.
 */
class LiteBoxAppContainer(context: Context) {
    internal val appContext: Context = context.applicationContext ?: context

    /** Process-scoped [Sandbox] resolved from the OS process suffix, defaulting safely on JVM tests. */
    val processSandbox: Sandbox = resolveProcessSandbox(appContext.packageName)

    internal val containerScope: CoroutineScope by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    private val startupEphemeralSslCleanupJob = AtomicReference<Job?>(null)
    private val snapshotRefreshRunning = AtomicBoolean(false)
    private val snapshotRefreshDirty = AtomicBoolean(false)

    /** Schedules an asynchronous coalesced rewrite of the startup policy snapshot in `filesDir`. */
    fun refreshStartupPolicySnapshotAsync() {
        snapshotRefreshDirty.set(true)
        if (!snapshotRefreshRunning.compareAndSet(false, true)) return
        launchSnapshotDrain()
    }

    private fun launchSnapshotDrain() {
        containerScope.launch(Dispatchers.IO) {
            try {
                while (snapshotRefreshDirty.getAndSet(false)) {
                    try {
                        val snapshot = buildStartupPolicySnapshot()
                        StartupPolicySnapshotStore.writeAtomically(appContext.filesDir, snapshot)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Non-fatal startup snapshot rewrite failure must never disrupt persistence callers.
                    }
                }
            } finally {
                snapshotRefreshRunning.set(false)
                if (snapshotRefreshDirty.get() && snapshotRefreshRunning.compareAndSet(false, true)) {
                    launchSnapshotDrain()
                }
            }
        }
    }

    /** Backfills the startup policy snapshot once in `:main` if missing on disk. */
    suspend fun backfillStartupPolicySnapshotIfMissing() {
        val target = StartupPolicySnapshotStore.snapshotFile(appContext.filesDir)
        if (target.isFile) return
        val snapshot = buildStartupPolicySnapshot()
        StartupPolicySnapshotStore.writeAtomically(appContext.filesDir, snapshot)
    }

    private suspend fun buildStartupPolicySnapshot(): StartupPolicySnapshot {
        val policies = sandboxPolicyRepository.getAllPolicies()
            .associateBy { it.sandboxId.storageKey }
        val customProfiles = sandboxPolicyRepository.getCustomProfiles()
            .associateBy { it.profileId }
        val liteAppSandboxes = buildMap {
            for (summary in liteAppRepository.getLiteAppsForHome()) {
                val sandbox = summary.sandbox?.takeIf { it.isNotBlank() } ?: continue
                put(summary.key, sandbox)
            }
        }
        return StartupPolicySnapshot(
            policies = policies,
            customProfiles = customProfiles,
            liteAppSandboxes = liteAppSandboxes,
        )
    }

    /** Registers the cold-start ephemeral colored-sandbox SSL cleanup [job] so TLS checks await it. */
    fun registerStartupEphemeralSslCleanup(job: Job) {
        startupEphemeralSslCleanupJob.set(job)
    }

    /** Suspends until any registered startup ephemeral colored-sandbox SSL cleanup job finishes. */
    suspend fun awaitStartupEphemeralSslCleanup() {
        startupEphemeralSslCleanupJob.get()?.join()
    }

    init {
        ProcessGuard.requireNonPhoenix("LiteBoxAppContainer")
    }

    val liteBoxDriver: SqlDriver by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ProcessGuard.requireNonPhoenix("litebox.db")
        DatabaseFactory.createLiteBoxDriver(appContext)
    }

    val prefsDriver: SqlDriver by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ProcessGuard.requireNonPhoenix("prefs.db")
        DatabaseFactory.createPrefsDriver(appContext)
    }

    val contentBlockerDriver: SqlDriver by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ProcessGuard.requireNonPhoenix("content-blocker.db")
        DatabaseFactory.createContentBlockerDriver(appContext)
    }

    val liteBoxDatabase: LiteBoxDatabase by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DatabaseFactory.createLiteBoxDatabase(liteBoxDriver)
    }

    val prefsDatabase: PrefsDatabase by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DatabaseFactory.createPrefsDatabase(prefsDriver)
    }

    val contentBlockerDatabase: ContentBlockerDatabase by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DatabaseFactory.createContentBlockerDatabase(contentBlockerDriver)
    }

    val liteAppRepository: LiteAppRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        LiteAppRepository(
            database = liteBoxDatabase,
            driver = liteBoxDriver,
            onSandboxAssignmentMutated = ::refreshStartupPolicySnapshotAsync,
        )
    }

    val feedRepository: FeedRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        FeedRepository(database = liteBoxDatabase)
    }

    val blockListRepository: BlockListRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        BlockListRepository(database = contentBlockerDatabase)
    }

    val userAgentPresetRepository: UserAgentPresetRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        UserAgentPresetRepository(database = liteBoxDatabase)
    }

    private val legacyPrefsFallback: LegacyPrefsFallback by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SharedPreferencesLegacyFallback { AppPreferences.sharedPreferences(appContext) }
    }

    val prefsRepository: PrefsRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PrefsRepository(database = prefsDatabase, legacyFallback = legacyPrefsFallback)
    }

    val sandboxPolicyRepository: SandboxPolicyRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SandboxPolicyRepository(
            database = liteBoxDatabase,
            onPolicyMutated = ::refreshStartupPolicySnapshotAsync,
        )
    }

    val domainUserAgentRuleRepository: DomainUserAgentRuleRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DomainUserAgentRuleRepository(database = liteBoxDatabase)
    }

    val sslOverrideRepositoryStore: SslOverrideRepositoryStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SslOverrideRepositoryStore(database = liteBoxDatabase)
    }

    val sandboxActivityRepository: SandboxActivityRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SandboxActivityRepository(database = liteBoxDatabase)
    }

    val storageV2Migrator: StorageV2Migrator by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        StorageV2Migrator(
            prefsDatabase = prefsDatabase,
            liteBoxDatabase = liteBoxDatabase,
            domainUserAgentRuleRepository = domainUserAgentRuleRepository,
            sslOverrideRepositoryStore = sslOverrideRepositoryStore,
            sandboxActivityRepository = sandboxActivityRepository,
            lockFile = File(appContext.filesDir, ".storage_v2_migration.lock"),
        )
    }

    val sandboxProcessController: SandboxProcessController by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SandboxProcessController(context = appContext)
    }

    val sandboxActiveDownloadTracker: SandboxActiveDownloadTracker by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SandboxActiveDownloadTracker(
            locksDir = File(appContext.filesDir, SandboxActiveDownloadTracker.DOWNLOAD_LOCKS_DIR_NAME),
        )
    }

    val sandboxIdleReaper: SandboxIdleReaper by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SandboxIdleReaper(
            processController = sandboxProcessController,
            prefsRepository = prefsRepository,
            activityRepository = sandboxActivityRepository,
            ensureMigratedFn = { storageV2Migrator.migrateIfNeeded() },
            sandboxPolicyRepository = sandboxPolicyRepository,
            wipeEphemeralColoredSandboxFn = { sandbox ->
                IncognitoDataCleaner.sweepStaleEphemeralColoredSandboxSync(
                    dataDir = appContext.dataDir,
                    cacheDir = appContext.cacheDir,
                    sandbox = sandbox,
                )
                sslOverrideRepositoryStore.clearForSandbox(SandboxId.BuiltIn(sandbox))
            },
            hasActiveDownloadFn = sandboxActiveDownloadTracker::hasActiveDownload,
        )
    }

    private val resolvedCacheDirs: ResolvedCacheDirs by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ProcessCachePaths.resolve(appContext.cacheDir, processSandbox)
    }

    val dynamicSandboxProxySelector: DynamicSandboxProxySelector by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DynamicSandboxProxySelector()
    }

    private val okHttpClientLazy = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val useSandboxProxy = processSandbox != Sandbox.DEFAULT
        NetworkClientProvider.createClient(
            cacheDir = resolvedCacheDirs.httpCacheDir,
            proxySelector = if (useSandboxProxy) dynamicSandboxProxySelector else null,
            socketFactory = if (useSandboxProxy) {
                TlsProxySocketFactory(activeProxyProvider = dynamicSandboxProxySelector::currentConfig)
            } else {
                null
            },
            proxyBlockedProvider = if (useSandboxProxy) dynamicSandboxProxySelector::isBlocked else { { false } },
            defaultUserAgentProvider = ::resolveMonitorUserAgent,
        )
    }

    val okHttpClient: OkHttpClient by okHttpClientLazy

    val sandboxProxyController: SandboxProxyController by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SandboxProxyController(
            processSandbox = processSandbox,
            dynamicProxySelector = dynamicSandboxProxySelector,
            evictAllFn = {
                if (okHttpClientLazy.isInitialized()) {
                    okHttpClient.connectionPool.evictAll()
                }
            },
        )
    }

    val sandboxAuthSessionManager: SandboxAuthSessionManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SandboxAuthSessionManager()
    }

    val httpFetcher: HttpFetcher by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        OkHttpFetcher(clientProvider = ::okHttpClient)
    }

    val okHttpEphemeralHttpDownloader: OkHttpEphemeralHttpDownloader by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        OkHttpEphemeralHttpDownloader(okHttpClientProvider = ::okHttpClient)
    }

    val oAuthHostsMatcher: OAuthHostsMatcher by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        OAuthHostsMatcher(
            bundledJsonProvider = { readAssetText(ASSET_OAUTH_HOSTS) },
            cacheDir = resolvedCacheDirs.oAuthCacheDir,
            httpFetcher = httpFetcher,
            customUrlProvider = { prefsRepository.getCustomOAuthHostsUrl() },
            md5Hex32 = RustCoreBridge::urlCacheMd532,
        )
    }

    private val rawBlockerEngineBridge: BlockerEngineBridge by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        object : BlockerEngineBridge {
            override suspend fun parseHostsText(rawHostsText: String): ParsedHostsResult =
                RustCoreBridge.parseHostsText(appContext, rawHostsText)

            override suspend fun replaceBlockedHosts(mergedHostsNewlineSeparated: String) {
                RustCoreBridge.replaceBlockedHosts(appContext, mergedHostsNewlineSeparated)
            }
        }
    }

    val contentBlockerHydrator: ContentBlockerHydrator by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ContentBlockerHydrator(
            blockListRepository = blockListRepository,
            blockerBridge = rawBlockerEngineBridge,
            scope = containerScope,
            ioDispatcher = Dispatchers.IO,
            snapshotFile = File(appContext.filesDir, RustCoreBridge.CONTENT_BLOCKER_SNAPSHOT_FILENAME),
            isMainProcess = processSandbox == Sandbox.DEFAULT,
            compileAndWriteSnapshotFn = { file, hosts ->
                RustCoreBridge.compileAndWriteBlockedSnapshot(appContext, file, hosts)
            },
            loadSnapshotFn = { file ->
                RustCoreBridge.loadBlockedSnapshot(appContext, file)
            },
        )
    }

    private val blockerEngineBridge: BlockerEngineBridge by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        object : BlockerEngineBridge {
            override suspend fun parseHostsText(rawHostsText: String): ParsedHostsResult =
                rawBlockerEngineBridge.parseHostsText(rawHostsText)

            override suspend fun replaceBlockedHosts(mergedHostsNewlineSeparated: String) {
                contentBlockerHydrator.markHydratedWithHosts(mergedHostsNewlineSeparated)
            }
        }
    }

    private val checksumVerifier: ChecksumVerifier by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        object : ChecksumVerifier {
            override fun verifySha256(data: ByteArray, expectedHexLowercase: String): Boolean =
                RustCoreBridge.verifySha256(data, expectedHexLowercase)

            override fun verifyMd5(data: ByteArray, expectedHexLowercase: String): Boolean =
                RustCoreBridge.verifyMd5(data, expectedHexLowercase)

            override fun verifyFileChecksums(
                file: File,
                expectedSha256Hex: String?,
                expectedMd5Hex: String?,
            ): Boolean = RustCoreBridge.verifyFileChecksums(
                filePath = file.absolutePath,
                expectedSha256Hex = expectedSha256Hex,
                expectedMd5Hex = expectedMd5Hex,
            )
        }
    }

    private val feedParserBridge: FeedParserBridge by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        object : FeedParserBridge {
            override suspend fun parseSyndicationFeed(
                feedBytes: ByteArray,
                sourceUrl: String,
                nowMs: Long,
            ): List<FeedArticleItem> =
                RustCoreBridge.parseSyndicationFeed(feedBytes, sourceUrl, nowMs)

            override suspend fun extractMonitorEntries(
                html: String,
                pageUrl: String,
                cssSelector: String?,
                nowMs: Long,
            ): List<FeedArticleItem> =
                RustCoreBridge.extractMonitorEntries(html, pageUrl, cssSelector, nowMs)

            override suspend fun deduplicateTitleIndices(
                candidateTitles: List<String>,
                existingTitles: List<String>,
            ): List<Int> =
                RustCoreBridge.deduplicateTitleIndices(candidateTitles, existingTitles)
        }
    }

    val notificationPresenter: AndroidFeedNotificationPresenter by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AndroidFeedNotificationPresenter(appContext)
    }

    val contentBlockerSyncCoordinator: ContentBlockerSyncCoordinator by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ContentBlockerSyncCoordinator(
            blockListRepository = blockListRepository,
            prefsRepository = prefsRepository,
            httpFetcher = httpFetcher,
            blockerBridge = blockerEngineBridge,
            bundledConfigProvider = { readAssetText(ASSET_CONTENT_BLOCKERS) },
        )
    }

    val userAgentSyncCoordinator: UserAgentSyncCoordinator by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        UserAgentSyncCoordinator(
            presetRepository = userAgentPresetRepository,
            prefsRepository = prefsRepository,
            httpFetcher = httpFetcher,
            bundledJsonProvider = { readAssetText(ASSET_USER_AGENTS) },
        )
    }

    val assetDownloadCoordinator: AssetDownloadCoordinator by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AssetDownloadCoordinator(
            filesDir = appContext.filesDir,
            httpFetcher = httpFetcher,
            checksumVerifier = checksumVerifier,
            bundledAssetProvider = { assetPath -> readAssetText(assetPath) },
        )
    }

    val userScriptDiskStore: UserScriptDiskStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        UserScriptDiskStore(filesDir = appContext.filesDir)
    }

    val endpointUserAgentResolver: EndpointUserAgentResolver by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        EndpointUserAgentResolver(
            prefsRepository = prefsRepository,
            oAuthHostsMatcher = oAuthHostsMatcher,
            chromeMajorVersionProvider = ::resolveChromeMajorVersion,
            resolveUserAgentFn = RustCoreBridge::resolveUserAgent,
            domainUserAgentRuleRepository = domainUserAgentRuleRepository,
            ensureMigratedFn = { storageV2Migrator.migrateIfNeeded() },
        )
    }

    val feedSyncCoordinator: FeedSyncCoordinator by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        FeedSyncCoordinator(
            feedRepository = feedRepository,
            prefsRepository = prefsRepository,
            httpFetcher = httpFetcher,
            feedParserBridge = feedParserBridge,
            notificationPresenter = notificationPresenter,
            monitorUserAgentProvider = ::resolveMonitorUserAgent,
            endpointUserAgentResolver = endpointUserAgentResolver::resolveForUrl,
            sandboxPolicyProvider = sandboxPolicyRepository::getPolicy,
            proxiedFetcherFactory = { proxyConfig ->
                val selector = DynamicSandboxProxySelector(initialConfig = proxyConfig)
                val client = NetworkClientProvider.createClient(
                    cacheDir = null,
                    proxySelector = selector,
                    socketFactory = TlsProxySocketFactory(activeProxyProvider = selector::currentConfig),
                    defaultUserAgentProvider = ::resolveMonitorUserAgent,
                )
                OkHttpFetcher(client = client)
            },
        )
    }

    val appUpgradeCoordinator: AppUpgradeCoordinator by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AppUpgradeCoordinator(
            prefsRepository = prefsRepository,
            debugLogger = { message ->
                if (BuildConfig.DEBUG) {
                    Log.d(UPGRADE_LOG_TAG, message)
                }
            },
            liteAppRepository = liteAppRepository,
            refreshBundledUserAgentsFn = {
                userAgentSyncCoordinator.sync(force = true) == SyncOutcome.Success
            },
            storageV2Migrator = storageV2Migrator,
        )
    }

    val workScheduler: WorkScheduler by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        WorkScheduler(
            context = appContext,
            prefsRepository = prefsRepository,
            feedRepository = feedRepository,
            notificationPresenter = notificationPresenter,
        )
    }

    val webViewDependenciesFactory: LiteBoxWebViewDependenciesFactory by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        LiteBoxWebViewDependenciesFactory(this)
    }

    /** Returns the process-cached reactive [DomainContainmentPolicyEvaluator] snapshot. */
    fun domainContainmentPolicySnapshot(): DomainContainmentPolicyEvaluator =
        webViewDependenciesFactory.domainContainmentPolicySnapshot()

    val imageLoader: ImageLoader by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        LiteBoxImageLoaderFactory.create(
            context = appContext,
            okHttpClient = okHttpClient,
            diskCacheDir = resolvedCacheDirs.coilCacheDir,
        )
    }

    val shortcutIconGenerator: ShortcutIconGenerator by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ShortcutIconGenerator(imageLoader = imageLoader)
    }

    val appShortcutsHelper: AppShortcutsHelper by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AppShortcutsHelper(
            iconGenerator = shortcutIconGenerator,
            launchIntentProvider = { liteApp ->
                MultiWindowRouter.buildShortcutLaunchIntent(appContext, liteApp)
            },
        )
    }

    val multiWindowRouter: MultiWindowRouter by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        MultiWindowRouter(
            context = appContext,
            liteAppRepository = liteAppRepository,
            feedRepository = feedRepository,
            prefsRepository = prefsRepository,
            beforeSandboxLaunchReapFn = ::reapBeforeSandboxLaunch,
            sandboxPolicyRepository = sandboxPolicyRepository,
            domainContainmentEvaluatorProvider = ::domainContainmentPolicySnapshot,
            multiProfileSupportedProvider = ::isMultiProfileSupported,
        )
    }

    /** Creates an Activity-scoped [MultiWindowRouter] avoiding unnecessary `FLAG_ACTIVITY_NEW_TASK` flags. */
    fun createActivityRouter(activity: ComponentActivity): MultiWindowRouter =
        MultiWindowRouter(
            context = appContext,
            liteAppRepository = liteAppRepository,
            feedRepository = feedRepository,
            prefsRepository = prefsRepository,
            activityLauncher = AndroidActivityLauncher(activity),
            beforeSandboxLaunchReapFn = ::reapBeforeSandboxLaunch,
            sandboxPolicyRepository = sandboxPolicyRepository,
            domainContainmentEvaluatorProvider = ::domainContainmentPolicySnapshot,
            multiProfileSupportedProvider = ::isMultiProfileSupported,
        )

    private fun isMultiProfileSupported(): Boolean = runCatching {
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
    }.getOrDefault(false)

    private suspend fun reapBeforeSandboxLaunch(target: Sandbox) {
        if (processSandbox != Sandbox.INCOGNITO && target.colorName != null) {
            sandboxIdleReaper.reap(SandboxReapTrigger.BeforeSandboxLaunch(target))
        }
    }

    /** Seeds `BUNDLED` User-Agent presets from offline assets when none exist, preserving `USER` rows. */
    suspend fun seedBundledUserAgentsIfEmpty() {
        seedBundledUserAgentsIfEmpty(
            presetRepository = userAgentPresetRepository,
            rawJsonProvider = { readAssetText(ASSET_USER_AGENTS) },
        )
    }

    /** Seeds `BUNDLED` Content Blocker lists from offline assets when the catalog is empty. */
    suspend fun seedBundledBlockListsIfEmpty() {
        seedBundledBlockListsIfEmpty(
            blockListRepository = blockListRepository,
            rawJsonProvider = { readAssetText(ASSET_CONTENT_BLOCKERS) },
        )
    }

    private val cachedChromeMajorVersion: String by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        runCatching {
            WebViewCompat.getCurrentWebViewPackage(appContext)
                ?.versionName
                ?.substringBefore('.')
                ?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        }.getOrNull() ?: DEFAULT_CHROME_MAJOR_VERSION
    }

    internal fun resolveChromeMajorVersion(): String = cachedChromeMajorVersion

    private val cachedMonitorUserAgent: String by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        RustCoreBridge.resolveUserAgent(chromeMajorVersion = resolveChromeMajorVersion(), settingValue = null).userAgent
    }

    internal fun resolveMonitorUserAgent(): String = cachedMonitorUserAgent

    private fun resolveProcessSandbox(packageName: String): Sandbox = runCatching {
        val processName = Application.getProcessName()
        val suffix = processName.removePrefix(packageName).removePrefix(":")
        Sandbox.fromProcessSuffix(suffix)
    }.getOrDefault(Sandbox.DEFAULT)

    private fun readAssetText(assetPath: String): String {
        val cleanPath = assetPath.trim().removePrefix("/")
        require(
            cleanPath.isNotEmpty() &&
                !cleanPath.contains("..") &&
                !cleanPath.contains('\\') &&
                !cleanPath.contains('\u0000'),
        ) {
            "Invalid bundled asset path: $assetPath"
        }
        return appContext.assets.open(cleanPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    internal companion object {
        private const val ASSET_CONTENT_BLOCKERS = "content-blockers.json"
        private const val ASSET_OAUTH_HOSTS = "oauth-hosts.json"
        private const val ASSET_USER_AGENTS = "user-agents.json"
        private const val DEFAULT_CHROME_MAJOR_VERSION = "131"
        private const val UPGRADE_LOG_TAG = "LiteBoxUpgrade"

        private val CRLF_REGEX = Regex("[\\r\\n]+")
        private val CATALOG_JSON = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        /** Seeds `BUNDLED` User-Agent presets when bundled count is `0`, stripping CRLF to spaces. */
        internal suspend fun seedBundledUserAgentsIfEmpty(
            presetRepository: UserAgentPresetRepository,
            rawJsonProvider: () -> String,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        ) {
            if (presetRepository.getBundledPresetCount() > 0) return
            val items = withContext(ioDispatcher) {
                val rawJson = try {
                    rawJsonProvider()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    return@withContext emptyList()
                }
                val decoded = try {
                    CATALOG_JSON.decodeFromString(BundledUserAgentsConfig.serializer(), rawJson)
                } catch (_: Exception) {
                    return@withContext emptyList()
                }
                decoded.userAgents.mapNotNull { item ->
                    val sanitizedTitle = item.title.replace(CRLF_REGEX, " ").trim()
                    val sanitizedUserAgent = item.userAgent.replace(CRLF_REGEX, " ").trim()
                    if (sanitizedTitle.isEmpty() || sanitizedUserAgent.isEmpty()) {
                        null
                    } else {
                        BundledUserAgentItem(title = sanitizedTitle, userAgent = sanitizedUserAgent)
                    }
                }
            }
            if (items.isNotEmpty()) {
                presetRepository.syncBundledPresets(items)
            }
        }

        /** Seeds `BUNDLED` Content Blocker lists offline when the local catalog is empty. */
        internal suspend fun seedBundledBlockListsIfEmpty(
            blockListRepository: BlockListRepository,
            rawJsonProvider: () -> String,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        ) {
            if (blockListRepository.getAllBlockLists().isNotEmpty()) return
            val items = withContext(ioDispatcher) {
                val rawJson = try {
                    rawJsonProvider()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    return@withContext emptyList()
                }
                val decoded = try {
                    CATALOG_JSON.decodeFromString(ContentBlockerConfig.serializer(), rawJson)
                } catch (_: Exception) {
                    return@withContext emptyList()
                }
                decoded.lists.orEmpty()
            }
            if (items.isNotEmpty()) {
                blockListRepository.syncBundledConfig(items)
            }
        }
    }
}
