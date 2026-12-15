package ai.id.vasperalabs.litebox.di

import android.content.Intent
import android.net.Uri
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.TestHttpFetcher
import ai.id.vasperalabs.litebox.core.database.BlockListRepository
import ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository
import ai.id.vasperalabs.litebox.core.database.SslOverrideRepositoryStore
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRule
import ai.id.vasperalabs.litebox.core.model.EffectiveUserAgentSource
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.network.OAuthHostsMatcher
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.openInMemoryBlockerDb
import ai.id.vasperalabs.litebox.openInMemoryLiteBoxDb
import ai.id.vasperalabs.litebox.openInMemoryPrefsDb
import ai.id.vasperalabs.litebox.core.webview.EphemeralHttpDownloader
import ai.id.vasperalabs.litebox.core.webview.ExternalIntentLauncher
import ai.id.vasperalabs.litebox.core.webview.InMemorySslOverrideRepository
import ai.id.vasperalabs.litebox.core.webview.WebNotificationHelper
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import ai.id.vasperalabs.litebox.workers.BlockerEngineBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uniffi.litebox_core.ContentBlockerEngine
import uniffi.litebox_core.ParsedHostsResult
import uniffi.litebox_core.cleanUrl
import uniffi.litebox_core.urlCacheMd532
import java.io.File
import java.util.concurrent.Executors

class LiteBoxWebViewDependenciesFactoryTest {
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var blockerDriver: JdbcSqliteDriver
    private lateinit var prefsRepository: PrefsRepository
    private lateinit var sslOverrideRepositoryStore: SslOverrideRepositoryStore
    private lateinit var domainUserAgentRuleRepository: DomainUserAgentRuleRepository
    private lateinit var blockListRepository: BlockListRepository
    private lateinit var oAuthHostsMatcher: OAuthHostsMatcher
    private lateinit var engine: ContentBlockerEngine
    private lateinit var hydrator: ContentBlockerHydrator
    private lateinit var factoryScope: CoroutineScope

    @Before
    fun setUp() {
        val prefs = openInMemoryPrefsDb()
        prefsDriver = prefs.driver
        prefsRepository = PrefsRepository(prefs.db, ioDispatcher = Dispatchers.IO)

        val liteBox = openInMemoryLiteBoxDb()
        liteBoxDriver = liteBox.driver
        sslOverrideRepositoryStore = SslOverrideRepositoryStore(liteBox.db, ioDispatcher = Dispatchers.IO)
        domainUserAgentRuleRepository = DomainUserAgentRuleRepository(liteBox.db, ioDispatcher = Dispatchers.IO)

        val blocker = openInMemoryBlockerDb()
        blockerDriver = blocker.driver
        blockListRepository = BlockListRepository(blocker.db, Dispatchers.IO)

        val pslBytes = File(requireNotNull(System.getProperty("litebox.pslAssetPath"))).readBytes()
        engine = ContentBlockerEngine(pslBytes)
        factoryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        hydrator = ContentBlockerHydrator(
            blockListRepository = blockListRepository,
            blockerBridge = object : BlockerEngineBridge {
                override suspend fun parseHostsText(rawHostsText: String): ParsedHostsResult =
                    engine.parseHostsText(rawHostsText)

                override suspend fun replaceBlockedHosts(mergedHostsNewlineSeparated: String) {
                    engine.replaceHosts(mergedHostsNewlineSeparated)
                }
            },
            scope = factoryScope,
            ioDispatcher = Dispatchers.IO,
        )

        val stubFetcher = TestHttpFetcher()

        oAuthHostsMatcher = OAuthHostsMatcher(
            bundledJsonProvider = { """{"hosts":["accounts.google.com"]}""" },
            cacheDir = null,
            httpFetcher = stubFetcher,
            md5Hex32 = ::urlCacheMd532,
        )
    }

    @After
    fun tearDown() {
        factoryScope.cancel()
        engine.close()
        blockerDriver.close()
        liteBoxDriver.close()
        prefsDriver.close()
    }

    @Test
    fun create_incognitoFlagOrIncognitoProcess_usesInMemorySslStoreIsolatedFromPrefsDb() = runBlocking {
        val nowMs = 1_700_000_000_000L
        val spkiNormal = "a".repeat(64)
        val spkiIncognito = "b".repeat(64)
        val spkiProcessIncognito = "c".repeat(64)

        sslOverrideRepositoryStore.grantOverride("normal-only.example", spkiNormal, ttlSeconds = 3_600L, nowMs = nowMs)

        val normalFactory = createFactory(processSandbox = Sandbox.DEFAULT)
        val normalDeps = normalFactory.create(incognito = false)
        assertTrue(normalDeps.sslOverrides.isAllowed("normal-only.example", spkiNormal, nowMs))
        normalDeps.sslOverrides.clearSessionOverrides()
        assertTrue(sslOverrideRepositoryStore.isAllowed("normal-only.example", spkiNormal, nowMs))

        val incognitoDeps = normalFactory.create(incognito = true)
        assertTrue(incognitoDeps.sslOverrides is InMemorySslOverrideRepository)
        assertFalse(incognitoDeps.sslOverrides.isAllowed("normal-only.example", spkiNormal, nowMs))
        incognitoDeps.sslOverrides.grantOverride("incognito-only.example", spkiIncognito, ttlSeconds = 3_600L, nowMs = nowMs)
        assertTrue(incognitoDeps.sslOverrides.isAllowed("incognito-only.example", spkiIncognito, nowMs))
        assertFalse(sslOverrideRepositoryStore.isAllowed("incognito-only.example", spkiIncognito, nowMs))

        val incognitoProcessFactory = createFactory(processSandbox = Sandbox.INCOGNITO)
        val processIncognitoDeps = incognitoProcessFactory.create(incognito = false)
        assertTrue(processIncognitoDeps.sslOverrides is InMemorySslOverrideRepository)
        assertFalse(processIncognitoDeps.sslOverrides.isAllowed("normal-only.example", spkiNormal, nowMs))
        processIncognitoDeps.sslOverrides.grantOverride("process-incognito.example", spkiProcessIncognito, ttlSeconds = 3_600L, nowMs = nowMs)
        assertFalse(sslOverrideRepositoryStore.isAllowed("process-incognito.example", spkiProcessIncognito, nowMs))
    }

    @Test
    fun refreshTrackingEnabled_updatesTrackingCleanerImmediately() = runBlocking {
        val factory = createFactory(processSandbox = Sandbox.DEFAULT)
        val deps = factory.create(incognito = false)
        assertFalse(deps.trackingCleaner.isEnabled())

        prefsRepository.setTrackingProtectionEnabled(true)
        factory.refreshTrackingEnabled()
        assertTrue(deps.trackingCleaner.isEnabled())

        val cleaned = deps.trackingCleaner.cleanUrl("https://example.com/item?utm_source=test&keep=1")
        assertEquals("https://example.com/item?keep=1", cleaned.cleanedUrl)
        assertEquals(1u, cleaned.removedParamCount)

        prefsRepository.setTrackingProtectionEnabled(false)
        factory.refreshTrackingEnabled()
        assertFalse(deps.trackingCleaner.isEnabled())
    }

    @Test
    fun domainUserAgentPolicy_defaultsOAuthEnabledUpdatesOnRefreshAndSharesReadOnlyRulesAcrossNormalAndIncognito() =
        runBlocking {
            val baseFirefox = CoreWebViewSettings(
                userAgent = FIREFOX_LINUX_UA,
                desktopMode = false,
            )
            val factory = createFactory(processSandbox = Sandbox.DEFAULT)
            val normalDeps = factory.create(incognito = false)
            val incognitoFlagDeps = factory.create(incognito = true)

            // Default OAuth compat is true even before any explicit refresh.
            val initialOAuth = normalDeps.domainUserAgentPolicy.resolveForUrl(
                url = "https://accounts.google.com/o/oauth2/auth",
                baseSettings = baseFirefox,
            )
            assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, initialOAuth.userAgent)
            assertEquals(EffectiveUserAgentSource.OAuthAutoFallback, initialOAuth.source)

            // Mutate stored rule + OAuth toggle and verify refreshTrackingEnabled() updates immediately.
            domainUserAgentRuleRepository.upsertRule(
                DomainUserAgentRule(
                    hostPattern = "*.reddit.com",
                    userAgent = SAFARI_MAC_UA,
                    enabled = true,
                ),
            )
            prefsRepository.setOAuthUaCompatEnabled(false)
            factory.refreshTrackingEnabled()

            val afterDisableOAuth = normalDeps.domainUserAgentPolicy.resolveForUrl(
                url = "https://accounts.google.com/o/oauth2/auth",
                baseSettings = baseFirefox,
            )
            assertEquals(FIREFOX_LINUX_UA, afterDisableOAuth.userAgent)
            assertEquals(EffectiveUserAgentSource.BaseProfile, afterDisableOAuth.source)

            val ruleMatchNormal = normalDeps.domainUserAgentPolicy.resolveForUrl(
                url = "https://old.reddit.com/r/kotlin",
                baseSettings = baseFirefox,
            )
            assertEquals(SAFARI_MAC_UA, ruleMatchNormal.userAgent)
            assertTrue(ruleMatchNormal.source is EffectiveUserAgentSource.DomainRule)

            // Read-only domain rules are shared safely across incognito=true and Sandbox.INCOGNITO while SSL remains isolated.
            val ruleMatchIncognitoFlag = incognitoFlagDeps.domainUserAgentPolicy.resolveForUrl(
                url = "https://old.reddit.com/r/kotlin",
                baseSettings = baseFirefox,
            )
            assertEquals(SAFARI_MAC_UA, ruleMatchIncognitoFlag.userAgent)
            assertTrue(ruleMatchIncognitoFlag.source is EffectiveUserAgentSource.DomainRule)
            assertTrue(incognitoFlagDeps.sslOverrides is InMemorySslOverrideRepository)

            val incognitoProcessFactory = createFactory(processSandbox = Sandbox.INCOGNITO)
            incognitoProcessFactory.refreshTrackingEnabled()
            val processIncognitoDeps = incognitoProcessFactory.create(incognito = false)
            val ruleMatchProcessIncognito = processIncognitoDeps.domainUserAgentPolicy.resolveForUrl(
                url = "https://reddit.com/",
                baseSettings = baseFirefox,
            )
            assertEquals(SAFARI_MAC_UA, ruleMatchProcessIncognito.userAgent)
            assertTrue(ruleMatchProcessIncognito.source is EffectiveUserAgentSource.DomainRule)
            assertTrue(processIncognitoDeps.sslOverrides is InMemorySslOverrideRepository)
        }

    @Test
    fun initFlowObservers_propagateDomainRulesAndOAuthToggleWithoutManualRefresh_andNullRuleStoreDefaultsCleanly() =
        runBlocking {
            val baseFirefox = CoreWebViewSettings(userAgent = FIREFOX_LINUX_UA)
            val observedFactory = createFactory(processSandbox = Sandbox.DEFAULT)
            val deps = observedFactory.create(incognito = false)

            domainUserAgentRuleRepository.upsertRule(
                DomainUserAgentRule(
                    hostPattern = "*.example.com",
                    userAgent = SAFARI_MAC_UA,
                    enabled = true,
                ),
            )
            prefsRepository.setOAuthUaCompatEnabled(false)

            withTimeout(3_000L) {
                while (true) {
                    val ruleEffective = deps.domainUserAgentPolicy.resolveForUrl(
                        url = "https://sub.example.com/",
                        baseSettings = baseFirefox,
                    )
                    val oauthEffective = deps.domainUserAgentPolicy.resolveForUrl(
                        url = "https://accounts.google.com/signin",
                        baseSettings = baseFirefox,
                    )
                    if (ruleEffective.userAgent == SAFARI_MAC_UA &&
                        oauthEffective.source == EffectiveUserAgentSource.BaseProfile
                    ) {
                        break
                    }
                    delay(15L)
                }
            }

            // Omitting optional domainUserAgentRuleRepository keeps OAuth compat enabled.
            val factoryWithoutRuleRepo = createFactory(processSandbox = Sandbox.DEFAULT, ruleRepository = null)
            prefsRepository.setOAuthUaCompatEnabled(true)
            factoryWithoutRuleRepo.refreshTrackingEnabled()
            val noStoreDeps = factoryWithoutRuleRepo.create(incognito = false)
            assertEquals(
                EffectiveUserAgentSource.OAuthAutoFallback,
                noStoreDeps.domainUserAgentPolicy.resolveForUrl(
                    url = "https://accounts.google.com/signin",
                    baseSettings = baseFirefox,
                ).source,
            )
            assertEquals(
                EffectiveUserAgentSource.BaseProfile,
                noStoreDeps.domainUserAgentPolicy.resolveForUrl(
                    url = "https://sub.example.com/",
                    baseSettings = baseFirefox,
                ).source,
            )
        }

    @Test
    fun create_isolatesSslOverridesPerSandboxAndAttachesEphemeralDownloaderOnlyInIncognito() = runBlocking {
        val nowMs = 1_700_000_000_000L
        val spkiRed = "1".repeat(64)
        val spkiBlue = "2".repeat(64)
        val spkiDefault = "3".repeat(64)

        val dummyDownloader = object : EphemeralHttpDownloader {
            override suspend fun downloadToFile(
                url: String,
                headers: Map<String, String>,
                targetFile: File,
                maxBytes: Long,
            ): Result<Unit> = Result.success(Unit)
        }

        val defaultFactory = createFactory(processSandbox = Sandbox.DEFAULT, downloader = dummyDownloader)
        val redFactory = createFactory(processSandbox = Sandbox.RED, downloader = dummyDownloader)
        val blueFactory = createFactory(processSandbox = Sandbox.BLUE, downloader = dummyDownloader)
        val incognitoFactory = createFactory(processSandbox = Sandbox.INCOGNITO, downloader = dummyDownloader)

        val defaultDeps = defaultFactory.create(incognito = false)
        val defaultIncognitoFlagDeps = defaultFactory.create(incognito = true)
        val redDeps = redFactory.create(incognito = false)
        val blueDeps = blueFactory.create(incognito = false)
        val incognitoProcessDeps = incognitoFactory.create(incognito = false)

        // Ephemeral downloader is wired for incognito=true, Sandbox.INCOGNITO, and isolated colored sandboxes.
        assertNull(defaultDeps.ephemeralHttpDownloader)
        assertNotNull(redDeps.ephemeralHttpDownloader)
        assertNotNull(blueDeps.ephemeralHttpDownloader)
        assertNotNull(defaultIncognitoFlagDeps.ephemeralHttpDownloader)
        assertNotNull(incognitoProcessDeps.ephemeralHttpDownloader)

        // Persistent SSL overrides are strictly scoped by processSandbox.
        defaultDeps.sslOverrides.grantOverride("shared.example", spkiDefault, ttlSeconds = 3_600L, nowMs = nowMs)
        redDeps.sslOverrides.grantOverride("shared.example", spkiRed, ttlSeconds = 3_600L, nowMs = nowMs)
        blueDeps.sslOverrides.grantOverride("shared.example", spkiBlue, ttlSeconds = 3_600L, nowMs = nowMs)

        assertTrue(defaultDeps.sslOverrides.isAllowed("shared.example", spkiDefault, nowMs))
        assertFalse(defaultDeps.sslOverrides.isAllowed("shared.example", spkiRed, nowMs))
        assertFalse(defaultDeps.sslOverrides.isAllowed("shared.example", spkiBlue, nowMs))

        assertTrue(redDeps.sslOverrides.isAllowed("shared.example", spkiRed, nowMs))
        assertFalse(redDeps.sslOverrides.isAllowed("shared.example", spkiDefault, nowMs))
        assertFalse(redDeps.sslOverrides.isAllowed("shared.example", spkiBlue, nowMs))

        assertTrue(blueDeps.sslOverrides.isAllowed("shared.example", spkiBlue, nowMs))
        assertFalse(blueDeps.sslOverrides.isAllowed("shared.example", spkiDefault, nowMs))
        assertFalse(blueDeps.sslOverrides.isAllowed("shared.example", spkiRed, nowMs))

        // Direct store queries verify per-sandbox key isolation in prefs.db.
        assertTrue(sslOverrideRepositoryStore.isAllowed("shared.example", spkiRed, nowMs, sandbox = Sandbox.RED))
        assertFalse(sslOverrideRepositoryStore.isAllowed("shared.example", spkiRed, nowMs, sandbox = Sandbox.BLUE))
        assertFalse(sslOverrideRepositoryStore.isAllowed("shared.example", spkiRed, nowMs, sandbox = Sandbox.DEFAULT))
    }

    @Test
    fun v2Repositories_scopeCustomProfileSslReactivelyCompileIndicesAndTriggerMigrationOffMainThread() = runBlocking {
        val liteBox = openInMemoryLiteBoxDb()
        val liteBoxDriver = liteBox.driver
        val liteBoxDb = liteBox.db
        try {
            val policyRepo = ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository(liteBoxDb, ioDispatcher = Dispatchers.IO)
            val uaRepo = ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository(liteBoxDb, ioDispatcher = Dispatchers.IO)
            val sslRepo = ai.id.vasperalabs.litebox.core.database.SslOverrideRepositoryStore(liteBoxDb, ioDispatcher = Dispatchers.IO)

            val workProfile = policyRepo.createCustomProfile("Work", "#1976D2")
            val workId = ai.id.vasperalabs.litebox.core.model.SandboxId.CustomProfile(workProfile.profileId)
            val personalProfile = policyRepo.createCustomProfile("Personal", "#388E3C")
            val personalId = ai.id.vasperalabs.litebox.core.model.SandboxId.CustomProfile(personalProfile.profileId)

            val migrationCalls = java.util.concurrent.atomic.AtomicInteger(0)
            val dummyDownloader = object : EphemeralHttpDownloader {
                override suspend fun downloadToFile(
                    url: String,
                    headers: Map<String, String>,
                    targetFile: File,
                    maxBytes: Long,
                ): Result<Unit> = Result.success(Unit)
            }
            val blockedProxyGate = object : ai.id.vasperalabs.litebox.core.webview.ProxyGateProvider {
                override fun isProxyBlocked(): Boolean = true
            }

            val factory = LiteBoxWebViewDependenciesFactory(
                processSandbox = Sandbox.DEFAULT,
                contentBlockerHydrator = hydrator,
                prefsRepository = prefsRepository,
                oAuthHostsMatcher = oAuthHostsMatcher,
                httpFetcher = TestHttpFetcher(),
                scope = factoryScope,
                notificationHelper = object : WebNotificationHelper {
                    override fun notifyBlobSaved(
                        filename: String,
                        mimeType: String,
                        contentUri: Uri,
                        autoOpenIntent: Intent?,
                    ) = Unit
                },
                externalIntentLauncher = object : ExternalIntentLauncher {
                    override fun launchNonHttpUri(rawUri: String): Boolean = false
                    override fun launchExternalHttpUrl(url: String): Boolean = false
                },
                chromeMajorVersionProvider = { "131" },
                isHostBlockedFn = { _, _ -> false },
                isUrlBlockedFn = { _, _ -> false },
                effectiveTldPlusOneFn = { host -> engine.effectiveTldPlusOne(host) },
                cleanUrlFn = ::cleanUrl,
                ephemeralHttpDownloader = dummyDownloader,
                sslOverrideRepositoryStore = sslRepo,
                domainUserAgentRuleRepository = uaRepo,
                sandboxPolicyRepository = policyRepo,
                ensureMigratedFn = { migrationCalls.incrementAndGet() },
                proxyGateProvider = blockedProxyGate,
            )

            // 1. CustomProfile SSL overrides are scoped per profileId in litebox.db.
            val nowMs = 1_700_000_000_000L
            val spkiWork = "a".repeat(64)
            val spkiPersonal = "b".repeat(64)
            val workDeps = factory.createForSandbox(
                sandboxId = workId,
                incognito = false,
                isEphemeralContainer = true,
            )
            val personalDeps = factory.createForSandbox(
                sandboxId = personalId,
                incognito = false,
                isEphemeralContainer = false,
            )
            assertNotNull(workDeps.ephemeralHttpDownloader)
            assertNull(personalDeps.ephemeralHttpDownloader)
            assertTrue(workDeps.proxyGate.isProxyBlocked())

            workDeps.sslOverrides.grantOverride("intra.example", spkiWork, 3_600L, nowMs)
            personalDeps.sslOverrides.grantOverride("intra.example", spkiPersonal, 3_600L, nowMs)
            assertTrue(workDeps.sslOverrides.isAllowed("intra.example", spkiWork, nowMs))
            assertFalse(workDeps.sslOverrides.isAllowed("intra.example", spkiPersonal, nowMs))
            assertTrue(personalDeps.sslOverrides.isAllowed("intra.example", spkiPersonal, nowMs))
            assertFalse(personalDeps.sslOverrides.isAllowed("intra.example", spkiWork, nowMs))
            assertTrue(migrationCalls.get() > 0)

            // 2. Reactive CompiledDomainUserAgentIndex + CompiledDomainContainmentIndex updates.
            uaRepo.upsertRule(
                DomainUserAgentRule(
                    hostPattern = "*.work.example",
                    userAgent = SAFARI_MAC_UA,
                    enabled = true,
                ),
            )
            policyRepo.upsertDomainRule(
                ai.id.vasperalabs.litebox.core.model.SandboxDomainRule(
                    hostPattern = "*.work.example",
                    sandboxId = workId,
                    enabled = true,
                ),
            )

            withTimeout(3_000L) {
                while (true) {
                    val ua = workDeps.domainUserAgentPolicy.resolveForUrl(
                        url = "https://portal.work.example/app",
                        baseSettings = CoreWebViewSettings(userAgent = FIREFOX_LINUX_UA),
                    )
                    val owner = workDeps.domainContainmentPolicy.resolveOwnerForUrl("https://portal.work.example/app")
                    if (ua.userAgent == SAFARI_MAC_UA && owner?.ownerSandboxId == workId) {
                        break
                    }
                    delay(15L)
                }
            }
        } finally {
            liteBoxDriver.close()
        }
    }

    @Test
    fun awaitInitialHydration_suspendsUntilPausedIoFinishesAndPopulatesAllTables() = runBlocking {
        val liteBox = openInMemoryLiteBoxDb()
        val liteBoxDriver = liteBox.driver
        val liteBoxDb = liteBox.db
        val pausedScope = CoroutineScope(SupervisorJob())
        try {
            val policyRepo = ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository(liteBoxDb, ioDispatcher = Dispatchers.IO)
            val uaRepo = ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository(liteBoxDb, ioDispatcher = Dispatchers.IO)
            val workId = ai.id.vasperalabs.litebox.core.model.SandboxId.BuiltIn(Sandbox.RED)

            prefsRepository.setTrackingProtectionEnabled(true)
            prefsRepository.setSearchQueryUrl("https://kagi.com/search?q=")
            uaRepo.upsertRule(
                DomainUserAgentRule(
                    hostPattern = "*.kagi.example",
                    userAgent = SAFARI_MAC_UA,
                    enabled = true,
                ),
            )
            policyRepo.upsertDomainRule(
                ai.id.vasperalabs.litebox.core.model.SandboxDomainRule(
                    hostPattern = "*.kagi.example",
                    sandboxId = workId,
                    enabled = true,
                ),
            )

            val ioGate = kotlinx.coroutines.CompletableDeferred<Unit>()
            val gatedIoDispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
                override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                    Dispatchers.IO.dispatch(context) {
                        runBlocking { ioGate.await() }
                        block.run()
                    }
                }
            }

            val coldFactory = LiteBoxWebViewDependenciesFactory(
                processSandbox = Sandbox.DEFAULT,
                contentBlockerHydrator = hydrator,
                prefsRepository = prefsRepository,
                sslOverrideRepositoryStore = sslOverrideRepositoryStore,
                oAuthHostsMatcher = oAuthHostsMatcher,
                httpFetcher = TestHttpFetcher(),
                scope = pausedScope,
                notificationHelper = object : WebNotificationHelper {
                    override fun notifyBlobSaved(
                        filename: String,
                        mimeType: String,
                        contentUri: Uri,
                        autoOpenIntent: Intent?,
                    ) = Unit
                },
                externalIntentLauncher = object : ExternalIntentLauncher {
                    override fun launchNonHttpUri(rawUri: String): Boolean = false
                    override fun launchExternalHttpUrl(url: String): Boolean = false
                },
                chromeMajorVersionProvider = { "131" },
                isHostBlockedFn = { _, _ -> false },
                isUrlBlockedFn = { _, _ -> false },
                effectiveTldPlusOneFn = { host -> engine.effectiveTldPlusOne(host) },
                cleanUrlFn = ::cleanUrl,
                ioDispatcher = gatedIoDispatcher,
                domainUserAgentRuleRepository = uaRepo,
                sandboxPolicyRepository = policyRepo,
            )

            // While ioDispatcher is paused, awaitInitialHydration must suspend until ioDispatcher resumes.
            val waitJob = async(Dispatchers.IO) {
                coldFactory.awaitInitialHydration(timeoutMs = 2_000L)
            }
            delay(50L)
            assertFalse("awaitInitialHydration must suspend while ioDispatcher is paused", waitJob.isCompleted)

            // Release ioDispatcher -> awaitInitialHydration completes and create() reflects all hydrated tables.
            ioGate.complete(Unit)
            withTimeout(2_000L) { waitJob.await() }

            val deps = coldFactory.create(incognito = false)
            assertTrue(deps.trackingCleaner.isEnabled())
            assertEquals("https://kagi.com/search?q=", deps.searchTemplateProvider())
            assertEquals(
                SAFARI_MAC_UA,
                deps.domainUserAgentPolicy.resolveForUrl(
                    url = "https://app.kagi.example/",
                    baseSettings = CoreWebViewSettings(userAgent = FIREFOX_LINUX_UA),
                ).userAgent,
            )
            assertEquals(
                workId,
                deps.domainContainmentPolicy.resolveOwnerForUrl("https://app.kagi.example/")?.ownerSandboxId,
            )

            // Reactive searchTemplate observation updates searchTemplateProvider without manual refresh.
            prefsRepository.setSearchQueryUrl("https://search.brave.com/search?q=")
            withTimeout(3_000L) {
                while (deps.searchTemplateProvider() != "https://search.brave.com/search?q=") {
                    delay(15L)
                }
            }
        } finally {
            pausedScope.cancel()
            liteBoxDriver.close()
        }
    }

    @Test
    fun refreshTrackingEnabled_survivesTransientRepoFailureAndRethrowsCancellation() = runBlocking {
        val liteBox = openInMemoryLiteBoxDb()
        val liteBoxDriver = liteBox.driver
        val liteBoxDb = liteBox.db
        try {
            val policyRepo = ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository(liteBoxDb, ioDispatcher = Dispatchers.IO)
            val uaRepo = ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository(liteBoxDb, ioDispatcher = Dispatchers.IO)
            val workId = ai.id.vasperalabs.litebox.core.model.SandboxId.BuiltIn(Sandbox.BLUE)

            var throwCancellation = false
            var migrateCalls = 0
            val factory = LiteBoxWebViewDependenciesFactory(
                processSandbox = Sandbox.DEFAULT,
                contentBlockerHydrator = hydrator,
                prefsRepository = prefsRepository,
                sslOverrideRepositoryStore = sslOverrideRepositoryStore,
                oAuthHostsMatcher = oAuthHostsMatcher,
                httpFetcher = TestHttpFetcher(),
                scope = factoryScope,
                notificationHelper = object : WebNotificationHelper {
                    override fun notifyBlobSaved(
                        filename: String,
                        mimeType: String,
                        contentUri: Uri,
                        autoOpenIntent: Intent?,
                    ) = Unit
                },
                externalIntentLauncher = object : ExternalIntentLauncher {
                    override fun launchNonHttpUri(rawUri: String): Boolean = false
                    override fun launchExternalHttpUrl(url: String): Boolean = false
                },
                chromeMajorVersionProvider = { "131" },
                isHostBlockedFn = { _, _ -> false },
                isUrlBlockedFn = { _, _ -> false },
                effectiveTldPlusOneFn = { host -> engine.effectiveTldPlusOne(host) },
                cleanUrlFn = ::cleanUrl,
                domainUserAgentRuleRepository = uaRepo,
                sandboxPolicyRepository = policyRepo,
                ensureMigratedFn = {
                    migrateCalls++
                    if (throwCancellation) {
                        throw kotlinx.coroutines.CancellationException("cancelled")
                    }
                },
            )
            factory.awaitInitialHydration()
            assertEquals(1, migrateCalls)

            // Close prefsDriver to simulate a transient SQLite failure on prefsRepository while liteBoxDb remains healthy.
            prefsDriver.close()
            uaRepo.upsertRule(
                DomainUserAgentRule(
                    hostPattern = "*.resilient.example",
                    userAgent = SAFARI_MAC_UA,
                    enabled = true,
                ),
            )
            policyRepo.upsertDomainRule(
                ai.id.vasperalabs.litebox.core.model.SandboxDomainRule(
                    hostPattern = "*.resilient.example",
                    sandboxId = workId,
                    enabled = true,
                ),
            )

            // Must NOT throw when prefsDriver is closed, runs migration once per refresh, and updates UA & containment tables.
            factory.refreshTrackingEnabled()
            assertEquals(2, migrateCalls)
            val deps = factory.create(incognito = false)
            assertEquals(
                SAFARI_MAC_UA,
                deps.domainUserAgentPolicy.resolveForUrl(
                    url = "https://sub.resilient.example/",
                    baseSettings = CoreWebViewSettings(userAgent = FIREFOX_LINUX_UA),
                ).userAgent,
            )
            assertEquals(
                workId,
                deps.domainContainmentPolicy.resolveOwnerForUrl("https://sub.resilient.example/")?.ownerSandboxId,
            )

            // CancellationException must still propagate.
            throwCancellation = true
            var caughtCancellation = false
            try {
                factory.refreshTrackingEnabled()
            } catch (_: kotlinx.coroutines.CancellationException) {
                caughtCancellation = true
            }
            assertTrue("Expected CancellationException to be rethrown", caughtCancellation)
        } finally {
            liteBoxDriver.close()
        }
    }

    @Test
    fun contentBlockerEvaluator_reportsHydratedAndSkipsRepeatBlockingAfterHydration() = runBlocking {
        val list = blockListRepository.addUserBlockList("Blocked", "https://lists.example/blocked.txt")!!
        blockListRepository.updateHosts(
            id = list.id,
            hostCount = 1L,
            hostsNewlineJoined = "blocked.example",
            updatedAtMs = 1_700_000_000_000L,
        )

        val parseHostsCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val replaceBlockedHostsCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val countingHydrator = ContentBlockerHydrator(
            blockListRepository = blockListRepository,
            blockerBridge = object : BlockerEngineBridge {
                override suspend fun parseHostsText(rawHostsText: String): ParsedHostsResult {
                    parseHostsCalls.incrementAndGet()
                    return engine.parseHostsText(rawHostsText)
                }

                override suspend fun replaceBlockedHosts(mergedHostsNewlineSeparated: String) {
                    replaceBlockedHostsCalls.incrementAndGet()
                    engine.replaceHosts(mergedHostsNewlineSeparated)
                }
            },
            scope = factoryScope,
            ioDispatcher = Dispatchers.IO,
        )

        val factory = LiteBoxWebViewDependenciesFactory(
            processSandbox = Sandbox.DEFAULT,
            contentBlockerHydrator = countingHydrator,
            prefsRepository = prefsRepository,
            sslOverrideRepositoryStore = sslOverrideRepositoryStore,
            oAuthHostsMatcher = oAuthHostsMatcher,
            httpFetcher = TestHttpFetcher(),
            scope = factoryScope,
            notificationHelper = object : WebNotificationHelper {
                override fun notifyBlobSaved(
                    filename: String,
                    mimeType: String,
                    contentUri: Uri,
                    autoOpenIntent: Intent?,
                ) = Unit
            },
            externalIntentLauncher = object : ExternalIntentLauncher {
                override fun launchNonHttpUri(rawUri: String): Boolean = false
                override fun launchExternalHttpUrl(url: String): Boolean = false
            },
            chromeMajorVersionProvider = { "131" },
            isHostBlockedFn = { host, checkEtld ->
                if (host.isNullOrEmpty()) false else engine.isHostBlocked(host, checkEtld)
            },
            isUrlBlockedFn = { url, checkEtld -> engine.isBlocked(url, checkEtld) },
            effectiveTldPlusOneFn = { host -> engine.effectiveTldPlusOne(host) },
            cleanUrlFn = ::cleanUrl,
        )
        val deps = factory.create(incognito = false)

        assertFalse(deps.contentBlocker.isHydrated())
        assertFalse(deps.contentBlocker.isHostBlocked("blocked.example", true))

        assertTrue(countingHydrator.ensureHydrated().isSuccess)
        assertEquals(0, parseHostsCalls.get())
        assertEquals(1, replaceBlockedHostsCalls.get())
        assertTrue(deps.contentBlocker.isHydrated())

        repeat(3) {
            deps.contentBlocker.ensureHydratedForSubresourceBlocking()
        }
        assertEquals(0, parseHostsCalls.get())
        assertEquals(1, replaceBlockedHostsCalls.get())
        assertTrue(deps.contentBlocker.isHostBlocked("blocked.example", true))
        assertFalse(deps.contentBlocker.isHostBlocked("allowed.example", true))
    }

    @Test
    fun persistentV2SslOverrides_awaitsStartupEphemeralCleanupBeforeReadAndWrite() = runBlocking {
        val liteBox = openInMemoryLiteBoxDb()
        val liteBoxDriver = liteBox.driver
        val liteBoxDb = liteBox.db
        val sqliteDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        try {
            val sslRepo = ai.id.vasperalabs.litebox.core.database.SslOverrideRepositoryStore(liteBoxDb, ioDispatcher = sqliteDispatcher)
            val redId = ai.id.vasperalabs.litebox.core.model.SandboxId.BuiltIn(Sandbox.RED)
            val nowMs = 1_700_000_000_000L
            val staleSpki = "a".repeat(64)
            val freshSpki = "b".repeat(64)

            // Pre-seed stale SSL override from a prior crashed ephemeral RED session.
            sslRepo.grantOverride("stale.example", staleSpki, ttlSeconds = 3_600L, nowMs = nowMs, sandboxId = redId)

            val startupCleanupGate = kotlinx.coroutines.CompletableDeferred<Unit>()
            val factory = LiteBoxWebViewDependenciesFactory(
                processSandbox = Sandbox.RED,
                contentBlockerHydrator = hydrator,
                prefsRepository = prefsRepository,
                oAuthHostsMatcher = oAuthHostsMatcher,
                httpFetcher = TestHttpFetcher(),
                scope = factoryScope,
                notificationHelper = object : WebNotificationHelper {
                    override fun notifyBlobSaved(
                        filename: String,
                        mimeType: String,
                        contentUri: Uri,
                        autoOpenIntent: Intent?,
                    ) = Unit
                },
                externalIntentLauncher = object : ExternalIntentLauncher {
                    override fun launchNonHttpUri(rawUri: String): Boolean = false
                    override fun launchExternalHttpUrl(url: String): Boolean = false
                },
                chromeMajorVersionProvider = { "131" },
                isHostBlockedFn = { _, _ -> false },
                isUrlBlockedFn = { _, _ -> false },
                effectiveTldPlusOneFn = { host -> engine.effectiveTldPlusOne(host) },
                cleanUrlFn = ::cleanUrl,
                sslOverrideRepositoryStore = sslRepo,
                awaitStartupSslCleanupFn = { startupCleanupGate.await() },
            )

            val redDeps = factory.createForSandbox(
                sandboxId = redId,
                incognito = false,
                isEphemeralContainer = true,
            )

            val readJob = async(Dispatchers.IO) {
                redDeps.sslOverrides.isAllowed("stale.example", staleSpki, nowMs)
            }
            val writeJob = async(Dispatchers.IO) {
                redDeps.sslOverrides.grantOverride("fresh.example", freshSpki, ttlSeconds = 3_600L, nowMs = nowMs)
            }

            delay(50L)
            assertFalse("isAllowed must await startup ephemeral SSL cleanup barrier", readJob.isCompleted)
            assertFalse("grantOverride must await startup ephemeral SSL cleanup barrier", writeJob.isCompleted)
            assertFalse(sslRepo.isAllowed("fresh.example", freshSpki, nowMs, redId))

            // Startup cleanup wipes RED's stale override, then releases the gate.
            sslRepo.clearForSandbox(redId)
            startupCleanupGate.complete(Unit)

            assertFalse(withTimeout(2_000L) { readJob.await() })
            withTimeout(2_000L) { writeJob.await() }
            assertTrue(redDeps.sslOverrides.isAllowed("fresh.example", freshSpki, nowMs))
        } finally {
            sqliteDispatcher.close()
            liteBoxDriver.close()
        }
    }

    @Test
    fun persistentV2SslOverrides_ignoresNonCancellationStartupBarrierFailureAndRethrowsCancellation() = runBlocking {
        val liteBox = openInMemoryLiteBoxDb()
        val liteBoxDriver = liteBox.driver
        val liteBoxDb = liteBox.db
        val sqliteDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        try {
            val sslRepo = ai.id.vasperalabs.litebox.core.database.SslOverrideRepositoryStore(liteBoxDb, ioDispatcher = sqliteDispatcher)
            val redId = ai.id.vasperalabs.litebox.core.model.SandboxId.BuiltIn(Sandbox.RED)
            val nowMs = 1_700_000_000_000L
            val spki = "c".repeat(64)
            sslRepo.grantOverride("keep.example", spki, 3_600L, nowMs, redId)

            var throwCancellation = false
            val factory = LiteBoxWebViewDependenciesFactory(
                processSandbox = Sandbox.RED,
                contentBlockerHydrator = hydrator,
                prefsRepository = prefsRepository,
                oAuthHostsMatcher = oAuthHostsMatcher,
                httpFetcher = TestHttpFetcher(),
                scope = factoryScope,
                notificationHelper = object : WebNotificationHelper {
                    override fun notifyBlobSaved(
                        filename: String,
                        mimeType: String,
                        contentUri: Uri,
                        autoOpenIntent: Intent?,
                    ) = Unit
                },
                externalIntentLauncher = object : ExternalIntentLauncher {
                    override fun launchNonHttpUri(rawUri: String): Boolean = false
                    override fun launchExternalHttpUrl(url: String): Boolean = false
                },
                chromeMajorVersionProvider = { "131" },
                isHostBlockedFn = { _, _ -> false },
                isUrlBlockedFn = { _, _ -> false },
                effectiveTldPlusOneFn = { host -> engine.effectiveTldPlusOne(host) },
                cleanUrlFn = ::cleanUrl,
                sslOverrideRepositoryStore = sslRepo,
                awaitStartupSslCleanupFn = {
                    if (throwCancellation) {
                        throw kotlinx.coroutines.CancellationException("cancelled")
                    } else {
                        throw IllegalStateException("non-fatal startup warning")
                    }
                },
            )

            val redDeps = factory.createForSandbox(sandboxId = redId, incognito = false, isEphemeralContainer = true)
            assertTrue(redDeps.sslOverrides.isAllowed("keep.example", spki, nowMs))

            throwCancellation = true
            var caughtCancellation = false
            try {
                redDeps.sslOverrides.isAllowed("keep.example", spki, nowMs)
            } catch (_: kotlinx.coroutines.CancellationException) {
                caughtCancellation = true
            }
            assertTrue("Expected CancellationException to propagate", caughtCancellation)
        } finally {
            sqliteDispatcher.close()
            liteBoxDriver.close()
        }
    }

    private fun createFactory(
        processSandbox: Sandbox,
        ruleRepository: DomainUserAgentRuleRepository? = domainUserAgentRuleRepository,
        downloader: EphemeralHttpDownloader? = null,
    ): LiteBoxWebViewDependenciesFactory =
        LiteBoxWebViewDependenciesFactory(
            processSandbox = processSandbox,
            contentBlockerHydrator = hydrator,
            prefsRepository = prefsRepository,
            sslOverrideRepositoryStore = sslOverrideRepositoryStore,
            oAuthHostsMatcher = oAuthHostsMatcher,
            httpFetcher = TestHttpFetcher(),
            scope = factoryScope,
            notificationHelper = object : WebNotificationHelper {
                override fun notifyBlobSaved(
                    filename: String,
                    mimeType: String,
                    contentUri: Uri,
                    autoOpenIntent: Intent?,
                ) = Unit
            },
            externalIntentLauncher = object : ExternalIntentLauncher {
                override fun launchNonHttpUri(rawUri: String): Boolean = false
                override fun launchExternalHttpUrl(url: String): Boolean = false
            },
            chromeMajorVersionProvider = { "131" },
            isHostBlockedFn = { host, checkEtld ->
                if (host.isNullOrEmpty()) false else engine.isHostBlocked(host, checkEtld)
            },
            isUrlBlockedFn = { url, checkEtld -> engine.isBlocked(url, checkEtld) },
            effectiveTldPlusOneFn = { host -> engine.effectiveTldPlusOne(host) },
            cleanUrlFn = ::cleanUrl,
            domainUserAgentRuleRepository = ruleRepository,
            ephemeralHttpDownloader = downloader,
        )

    private companion object {
        const val FIREFOX_LINUX_UA =
            "Mozilla/5.0 (X11; Linux x86_64; rv:136.0) Gecko/20100101 Firefox/136.0"
        const val SAFARI_MAC_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7_1) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Safari/605.1.15"
    }
}
