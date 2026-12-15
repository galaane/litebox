package ai.id.vasperalabs.litebox.core.webview

import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.OutboundContainmentMode
import ai.id.vasperalabs.litebox.core.model.Permissions
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CoreWebViewMultiProfileTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testProfile = "profile.work"

    @Before
    fun setUp() {
        WebViewProfileRegistry.clearForTesting()
    }

    @After
    fun tearDown() {
        WebViewProfileRegistry.clearForTesting()
    }

    @Test
    fun resolveWebViewProfileSetup_requiresMainThreadBeforeMultiProfileCheckOrSetProfile() {
        var checkedSupport = false
        var setProfileCalled = false
        val ops = FakeProfileOps(
            mainThread = false,
            multiProfileSupported = true,
            onCheckSupport = { checkedSupport = true },
            onSetProfile = { setProfileCalled = true },
        )

        var thrown: IllegalStateException? = null
        try {
            resolveWebViewProfileSetup(testProfile, ops)
        } catch (e: IllegalStateException) {
            thrown = e
        }

        assertTrue("Expected IllegalStateException off Main thread", thrown != null)
        assertFalse(checkedSupport)
        assertFalse(setProfileCalled)
    }

    @Test
    fun resolveWebViewProfileSetup_checksMultiProfileBeforeSetProfile() {
        val events = mutableListOf<String>()
        val ops = FakeProfileOps(
            mainThread = true,
            multiProfileSupported = false,
            onCheckSupport = { events += "checkSupport" },
            onSetProfile = { events += "setProfile:$it" },
        )

        var thrown: IllegalStateException? = null
        try {
            resolveWebViewProfileSetup(testProfile, ops)
        } catch (e: IllegalStateException) {
            thrown = e
        }

        assertTrue("Expected IllegalStateException when MULTI_PROFILE unsupported", thrown != null)
        assertEquals(listOf("checkSupport"), events)
    }

    @Test
    fun resolveWebViewProfileSetup_bindsProfileAndPropagatesProfileCookieManagerBeforeSettings() {
        val events = mutableListOf<String>()
        val ops = FakeProfileOps(
            mainThread = true,
            multiProfileSupported = true,
            profileCookieManager = "cookie-jar:profile.work",
            defaultCookie = "cookie-jar:default",
            onCheckSupport = { events += "checkSupport" },
            onSetProfile = { events += "setProfile:$it" },
            onGetCookieManager = { events += "getProfileCookieManager" },
        )

        val result = resolveWebViewProfileSetup(testProfile, ops)

        assertEquals(
            listOf("checkSupport", "setProfile:profile.work", "getProfileCookieManager"),
            events,
        )
        assertEquals("profile.work", result.profileName)
        assertTrue(result.profileApplied)
        assertEquals("cookie-jar:profile.work", result.cookieManager)

        // Null profile falls back cleanly to default CookieManager without setProfile
        val defaultResult = resolveWebViewProfileSetup(null, ops)
        assertNull(defaultResult.profileName)
        assertFalse(defaultResult.profileApplied)
        assertEquals("cookie-jar:default", defaultResult.cookieManager)
    }

    @Test
    fun buildPopupWebViewConfig_preservesIdenticalProfileNameAndPolicyForMainAndPopup() {
        val mainConfig = CoreWebViewConfig(
            tag = "main",
            incognito = false,
            primaryHostEtldPlusOne = "slack.com",
            supportsPopupWindows = true,
            initialSettings = CoreWebViewSettings(),
            initialPermissions = Permissions(),
            sandboxId = SandboxId.CustomProfile("profile.work"),
            webViewProfileName = "profile.work",
            isEphemeralContainer = true,
            outboundContainmentMode = OutboundContainmentMode.ROUTE_TO_INCOGNITO,
            isLaunchedExplicitlyByKey = true,
            assignedLiteAppSandboxKey = "profile.work",
        )

        val popupConfig = CoreWebView.buildPopupWebViewConfig(mainConfig, popupTag = "popup")

        assertEquals("popup", popupConfig.tag)
        assertFalse(popupConfig.supportsPopupWindows)
        assertTrue(mainConfig.extractPageSource)
        assertFalse(popupConfig.extractPageSource)
        assertEquals(mainConfig.sandboxId, popupConfig.sandboxId)
        assertEquals(mainConfig.webViewProfileName, popupConfig.webViewProfileName)
        assertEquals(mainConfig.isEphemeralContainer, popupConfig.isEphemeralContainer)
        assertEquals(mainConfig.outboundContainmentMode, popupConfig.outboundContainmentMode)
        assertEquals(mainConfig.isLaunchedExplicitlyByKey, popupConfig.isLaunchedExplicitlyByKey)
        assertEquals(mainConfig.assignedLiteAppSandboxKey, popupConfig.assignedLiteAppSandboxKey)

        val mainOps = FakeProfileOps(
            mainThread = true,
            multiProfileSupported = true,
            profileCookieManager = "cookie-jar:profile.work",
        )
        val popupOps = FakeProfileOps(
            mainThread = true,
            multiProfileSupported = true,
            profileCookieManager = "cookie-jar:profile.work",
        )
        val mainSetup = resolveWebViewProfileSetup(mainConfig.webViewProfileName, mainOps)
        val popupSetup = resolveWebViewProfileSetup(popupConfig.webViewProfileName, popupOps)

        assertEquals(mainSetup.profileName, popupSetup.profileName)
        assertEquals(mainSetup.cookieManager, popupSetup.cookieManager)
    }

    @Test
    fun deleteProfileIfUnused_onlyDeletesWhenZeroActiveWebViewsRemainAndOnMainThread() {
        val deletedProfiles = mutableListOf<String>()
        val storeOps = object : WebViewProfileStoreOps {
            override fun isMainThread(): Boolean = true
            override fun isMultiProfileSupported(): Boolean = true
            override fun deleteProfile(profileName: String): Boolean {
                deletedProfiles += profileName
                return true
            }

            override fun clearDefaultWebStorageAndCookies() = Unit
            override fun clearProfileWebStorageAndCookies(profileName: String) = Unit
        }

        WebViewProfileRegistry.registerUse("profile.work") // main
        WebViewProfileRegistry.registerUse("profile.work") // popup
        assertEquals(2, WebViewProfileRegistry.activeUseCount("profile.work"))

        // Popup closes while main stays alive -> must NOT deleteProfile
        assertEquals(1, WebViewProfileRegistry.unregisterUse("profile.work"))
        assertFalse(deleteProfileIfUnused("profile.work", storeOps))
        assertTrue(deletedProfiles.isEmpty())

        // Main closes -> active count reaches 0 -> deleteProfile runs
        assertEquals(0, WebViewProfileRegistry.unregisterUse("profile.work"))
        assertTrue(deleteProfileIfUnused("profile.work", storeOps))
        assertEquals(listOf("profile.work"), deletedProfiles)
    }

    @Test
    fun ephemeralCustomProfileTeardown_popupClosePreservesDownloadsAndSslUntilLastWebViewDestroyed() = runTest {
        val root = tempFolder.newFolder("shared-profile-teardown")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val workId = SandboxId.CustomProfile("profile.work")

        val ephemeralDownloadsDir = IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(cacheDir, workId.storageKey)
            .apply { mkdirs() }
        val downloadedFile = File(ephemeralDownloadsDir, "invoice.pdf").apply { writeText("pdf-data") }

        val deletedProfiles = mutableListOf<String>()
        val clearedSslSandboxes = mutableListOf<SandboxId>()
        val storeOps = object : WebViewProfileStoreOps {
            override fun isMainThread(): Boolean = true
            override fun isMultiProfileSupported(): Boolean = true
            override fun deleteProfile(profileName: String): Boolean {
                deletedProfiles += profileName
                return true
            }

            override fun clearDefaultWebStorageAndCookies() = Unit
            override fun clearProfileWebStorageAndCookies(profileName: String) = Unit
        }
        val sslRepo = object : SslOverrideRepository {
            override suspend fun isAllowed(host: String, spkiSha256Hex: String, nowMs: Long): Boolean = false
            override suspend fun grantOverride(host: String, spkiSha256Hex: String, ttlSeconds: Long, nowMs: Long) = Unit
            override suspend fun clearForSandbox(sandboxId: SandboxId) {
                clearedSslSandboxes += sandboxId
            }
        }

        // Parent main WebView and popup WebView both active on ephemeral profile.work
        WebViewProfileRegistry.registerUse("profile.work")
        WebViewProfileRegistry.registerUse("profile.work")

        // 1. Popup WebView destroyed with default clearEphemeralStorage = true -> must preserve downloads, SSL, and profile!
        val shouldCleanOnPopup = releaseProfileUseAndDeleteIfUnused(
            boundProfileName = "profile.work",
            runEphemeralCleanup = true,
            storeOps = storeOps,
        )
        assertFalse(shouldCleanOnPopup)
        runEphemeralStorageCleanup(
            shouldRun = shouldCleanOnPopup,
            sandboxId = workId,
            boundProfileName = "profile.work",
            dataDir = dataDir,
            cacheDir = cacheDir,
            sslOverrides = sslRepo,
        )

        assertTrue(downloadedFile.exists())
        assertTrue(deletedProfiles.isEmpty())
        assertTrue(clearedSslSandboxes.isEmpty())
        assertEquals(1, WebViewProfileRegistry.activeUseCount("profile.work"))

        // 2. Parent WebView destroyed with clearEphemeralStorage = true -> last user gone -> wipes everything!
        val shouldCleanOnMain = releaseProfileUseAndDeleteIfUnused(
            boundProfileName = "profile.work",
            runEphemeralCleanup = true,
            storeOps = storeOps,
        )
        assertTrue(shouldCleanOnMain)
        runEphemeralStorageCleanup(
            shouldRun = shouldCleanOnMain,
            sandboxId = workId,
            boundProfileName = "profile.work",
            dataDir = dataDir,
            cacheDir = cacheDir,
            sslOverrides = sslRepo,
        )

        assertFalse(ephemeralDownloadsDir.exists())
        assertFalse(downloadedFile.exists())
        assertEquals(listOf("profile.work"), deletedProfiles)
        assertEquals(listOf(workId), clearedSslSandboxes)
        assertEquals(0, WebViewProfileRegistry.activeUseCount("profile.work"))
    }

    @Test
    fun ephemeralDefaultSandboxTeardown_clearsDefaultWebStorageDownloadsAndSslWhilePreservingOthers() = runTest {
        val defaultId = SandboxId.BuiltIn(Sandbox.DEFAULT)
        assertTrue(
            shouldClearDefaultWebStorageOnEphemeralTeardown(
                runIncognitoCleanup = false,
                runEphemeralCleanup = true,
                boundProfileName = null,
                effectiveSandboxId = defaultId,
            ),
        )
        assertTrue(
            shouldClearDefaultWebStorageOnEphemeralTeardown(
                runIncognitoCleanup = false,
                runEphemeralCleanup = true,
                boundProfileName = null,
                effectiveSandboxId = SandboxId.BuiltIn(Sandbox.RED),
            ),
        )
        assertFalse(
            shouldClearDefaultWebStorageOnEphemeralTeardown(
                runIncognitoCleanup = false,
                runEphemeralCleanup = true,
                boundProfileName = null,
                effectiveSandboxId = SandboxId.BuiltIn(Sandbox.INCOGNITO),
            ),
        )
        assertFalse(
            shouldClearDefaultWebStorageOnEphemeralTeardown(
                runIncognitoCleanup = false,
                runEphemeralCleanup = true,
                boundProfileName = null,
                effectiveSandboxId = SandboxId.CustomProfile("profile.work"),
            ),
        )
        assertFalse(
            shouldClearDefaultWebStorageOnEphemeralTeardown(
                runIncognitoCleanup = true,
                runEphemeralCleanup = true,
                boundProfileName = null,
                effectiveSandboxId = defaultId,
            ),
        )
        assertFalse(
            shouldClearDefaultWebStorageOnEphemeralTeardown(
                runIncognitoCleanup = false,
                runEphemeralCleanup = false,
                boundProfileName = null,
                effectiveSandboxId = defaultId,
            ),
        )
        assertFalse(
            shouldClearDefaultWebStorageOnEphemeralTeardown(
                runIncognitoCleanup = false,
                runEphemeralCleanup = true,
                boundProfileName = "profile.work",
                effectiveSandboxId = defaultId,
            ),
        )

        val root = tempFolder.newFolder("default-ephemeral-teardown")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val defaultDownloadsDir = IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(
            cacheDir = cacheDir,
            storageKey = Sandbox.DEFAULT.suffix,
        ).apply { mkdirs() }
        val defaultFile = File(defaultDownloadsDir, "default-temp.pdf").apply { writeText("default") }

        val workDownloadsDir = IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(
            cacheDir = cacheDir,
            storageKey = "profile.work",
        ).apply { mkdirs() }
        val workFile = File(workDownloadsDir, "keep.pdf").apply { writeText("keep") }

        val clearedSsl = mutableListOf<SandboxId>()
        val sslRepo = object : SslOverrideRepository {
            override suspend fun isAllowed(host: String, spkiSha256Hex: String, nowMs: Long): Boolean = false
            override suspend fun grantOverride(host: String, spkiSha256Hex: String, ttlSeconds: Long, nowMs: Long) = Unit
            override suspend fun clearForSandbox(sandboxId: SandboxId) {
                clearedSsl += sandboxId
            }
        }

        runEphemeralStorageCleanup(
            shouldRun = true,
            sandboxId = defaultId,
            boundProfileName = null,
            dataDir = dataDir,
            cacheDir = cacheDir,
            sslOverrides = sslRepo,
        )

        assertFalse(defaultDownloadsDir.exists())
        assertFalse(defaultFile.exists())
        assertEquals(listOf(defaultId), clearedSsl)
        assertTrue(workFile.exists())
    }

    private class FakeProfileOps(
        private val mainThread: Boolean,
        private val multiProfileSupported: Boolean,
        private val profileCookieManager: String? = "cookie-jar:profile",
        private val defaultCookie: String = "cookie-jar:default",
        private val onCheckSupport: () -> Unit = {},
        private val onSetProfile: (String) -> Unit = {},
        private val onGetCookieManager: () -> Unit = {},
    ) : WebViewProfileOps<String> {
        override fun isMainThread(): Boolean = mainThread
        override fun isMultiProfileSupported(): Boolean {
            onCheckSupport()
            return multiProfileSupported
        }

        override fun setWebViewProfile(profileName: String) {
            onSetProfile(profileName)
        }

        override fun getWebViewProfileCookieManager(): String? {
            onGetCookieManager()
            return profileCookieManager
        }

        override fun defaultCookieManager(): String = defaultCookie
    }
}
