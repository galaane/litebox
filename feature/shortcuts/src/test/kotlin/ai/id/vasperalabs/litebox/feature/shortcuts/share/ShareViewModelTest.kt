package ai.id.vasperalabs.litebox.feature.shortcuts.share

import ai.id.vasperalabs.litebox.core.model.BrowserDestination
import ai.id.vasperalabs.litebox.core.model.EnabledEndpoint
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.model.LiteAppLaunchRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uniffi.litebox_core.extractFirstUrl
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class ShareViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun init_sharedTextWithUrl_extractsUrlExpandsTargetsAndFiltersInvalid() = runTest(testDispatcher) {
        val filesDir = tempFolder.newFolder("files-url")
        val iconFile = File(filesDir, "icons/news-1.png").apply {
            parentFile!!.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        val endpoints = listOf(
            EnabledEndpoint(
                endpointId = 10L,
                liteAppKey = "news-1",
                role = EndpointRole.SHARE,
                url = "https://share.example/bookmark?u=%u",
                endpointName = "Save URL",
                liteAppName = "News App",
                startUrl = "https://news.example/",
                themeColorHex = "#112233",
            ),
            EnabledEndpoint(
                endpointId = 11L,
                liteAppKey = "notes-1",
                role = EndpointRole.SHARE,
                url = "https://notes.example/new?title=%t&raw=%s",
                endpointName = "Clip Note",
                liteAppName = "Notes",
                startUrl = "https://notes.example/",
                themeColorHex = "#445566",
            ),
            EnabledEndpoint(
                endpointId = 12L,
                liteAppKey = "bad-1",
                role = EndpointRole.SHARE,
                url = "javascript:alert(%s)",
                endpointName = "Unsafe",
                liteAppName = "Unsafe App",
                startUrl = "https://unsafe.example/",
            ),
        )

        val viewModel = ShareViewModel(
            rawText = "Read https://news.example/post?a=1 great",
            filesDir = filesDir,
            loadShareEndpoints = { endpoints },
            ioDispatcher = testDispatcher,
            extractFirstUrl = ::extractFirstUrl,
        )
        advanceUntilIdle()

        val state = viewModel.state.value
        assertFalse(state.isLoading)
        assertEquals("https://news.example/post?a=1", state.extractedUrl)
        assertEquals(2, state.targets.size)
        assertEquals(
            "https://share.example/bookmark?u=https%3A%2F%2Fnews.example%2Fpost%3Fa%3D1",
            state.targets[0].expandedUrl,
        )
        assertEquals(iconFile.canonicalFile, state.targets[0].iconFile)
        assertEquals(
            "https://notes.example/new?title=Read%20great&raw=Read%20https%3A%2F%2Fnews.example%2Fpost%3Fa%3D1%20great",
            state.targets[1].expandedUrl,
        )
        assertNull(state.targets[1].iconFile)
        assertTrue(state.targets.none { it.endpointId == 12L })
    }

    @Test
    fun init_plainTextWithoutUrl_dropsUrlOnlyEndpointAndKeepsTextEndpoint() = runTest(testDispatcher) {
        val filesDir = tempFolder.newFolder("files-plain")
        val endpoints = listOf(
            EnabledEndpoint(
                endpointId = 20L,
                liteAppKey = "url-only",
                role = EndpointRole.SHARE,
                url = "https://bookmark.example/add?url=%u",
                endpointName = "Bookmark",
                liteAppName = "Bookmarks",
                startUrl = "https://bookmark.example/",
            ),
            EnabledEndpoint(
                endpointId = 21L,
                liteAppKey = "text-ok",
                role = EndpointRole.SHARE,
                url = "https://search.example/?q=%s",
                endpointName = "Search",
                liteAppName = "Search App",
                startUrl = "https://search.example/",
            ),
        )

        val viewModel = ShareViewModel(
            rawText = "just plain notes",
            filesDir = filesDir,
            loadShareEndpoints = { endpoints },
            ioDispatcher = testDispatcher,
            extractFirstUrl = ::extractFirstUrl,
        )
        advanceUntilIdle()

        val state = viewModel.state.value
        assertFalse(state.isLoading)
        assertNull(state.extractedUrl)
        assertEquals(1, state.targets.size)
        assertEquals(21L, state.targets.single().endpointId)
        assertEquals("https://search.example/?q=just%20plain%20notes", state.targets.single().expandedUrl)
    }

    @Test
    fun onEvent_openInBrowserAndReader_emitsForceIncognitoFalseLaunchRequests() = runTest(testDispatcher) {
        val filesDir = tempFolder.newFolder("files-events")
        val rawText = "Check https://article.example/story"
        val endpoints = listOf(
            EnabledEndpoint(
                endpointId = 30L,
                liteAppKey = "target-app",
                role = EndpointRole.SHARE,
                url = "https://target.example/share?url=%u",
                endpointName = "Share Here",
                liteAppName = "Target App",
                startUrl = "https://target.example/",
            ),
        )

        val viewModel = ShareViewModel(
            rawText = rawText,
            filesDir = filesDir,
            loadShareEndpoints = { endpoints },
            ioDispatcher = testDispatcher,
            extractFirstUrl = ::extractFirstUrl,
        )
        val emitted = mutableListOf<ShareEffect>()
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.effects.collect { emitted.add(it) }
        }
        advanceUntilIdle()

        val target = viewModel.state.value.targets.single()
        viewModel.onEvent(ShareEvent.OpenInBrowser)
        viewModel.onEvent(ShareEvent.OpenInReader)
        viewModel.onEvent(ShareEvent.SelectTarget(target))
        viewModel.onEvent(ShareEvent.OpenSystemShare)
        viewModel.onEvent(ShareEvent.Dismiss)
        advanceUntilIdle()

        assertEquals(
            listOf(
                ShareEffect.LaunchRequest(
                    LiteAppLaunchRequest(
                        url = "https://article.example/story",
                        destination = BrowserDestination.WEB,
                        forceIncognito = false,
                    ),
                ),
                ShareEffect.LaunchRequest(
                    LiteAppLaunchRequest(
                        url = "https://article.example/story",
                        destination = BrowserDestination.READER,
                        forceIncognito = false,
                    ),
                ),
                ShareEffect.LaunchRequest(
                    LiteAppLaunchRequest(
                        liteAppKey = target.liteAppKey,
                        url = target.expandedUrl,
                        destination = BrowserDestination.WEB,
                        forceIncognito = false,
                    ),
                ),
                ShareEffect.LaunchSystemShare(rawText),
                ShareEffect.Finish,
            ),
            emitted,
        )
        collectJob.cancel()
    }

    @Test
    fun onEvent_openInBrowserWhenNoUrl_emitsNothing() = runTest(testDispatcher) {
        val filesDir = tempFolder.newFolder("files-no-url")
        val viewModel = ShareViewModel(
            rawText = "plain text without link",
            filesDir = filesDir,
            loadShareEndpoints = { emptyList() },
            ioDispatcher = testDispatcher,
            extractFirstUrl = ::extractFirstUrl,
        )
        val emitted = mutableListOf<ShareEffect>()
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.effects.collect { emitted.add(it) }
        }
        advanceUntilIdle()

        viewModel.onEvent(ShareEvent.OpenInBrowser)
        viewModel.onEvent(ShareEvent.OpenInReader)
        advanceUntilIdle()

        assertTrue(emitted.isEmpty())
        collectJob.cancel()
    }

    @Test
    fun onEvent_pendingEffectLatchesAndClearsAcrossAllEvents() = runTest(testDispatcher) {
        val filesDir = tempFolder.newFolder("files-pending")
        val rawText = "Check https://article.example/story"
        val endpoints = listOf(
            EnabledEndpoint(
                endpointId = 30L,
                liteAppKey = "target-app",
                role = EndpointRole.SHARE,
                url = "https://target.example/share?url=%u",
                endpointName = "Share Here",
                liteAppName = "Target App",
                startUrl = "https://target.example/",
            ),
        )

        val viewModel = ShareViewModel(
            rawText = rawText,
            filesDir = filesDir,
            loadShareEndpoints = { endpoints },
            ioDispatcher = testDispatcher,
            extractFirstUrl = ::extractFirstUrl,
        )
        advanceUntilIdle()

        assertNull(viewModel.pendingEffect.value)

        val target = viewModel.state.value.targets.single()
        viewModel.onEvent(ShareEvent.SelectTarget(target))
        assertEquals(
            ShareEffect.LaunchRequest(
                LiteAppLaunchRequest(
                    liteAppKey = target.liteAppKey,
                    url = target.expandedUrl,
                    destination = BrowserDestination.WEB,
                    forceIncognito = false,
                ),
            ),
            viewModel.pendingEffect.value,
        )
        viewModel.clearPendingEffect()
        assertNull(viewModel.pendingEffect.value)

        viewModel.onEvent(ShareEvent.OpenInBrowser)
        assertEquals(
            ShareEffect.LaunchRequest(
                LiteAppLaunchRequest(
                    url = "https://article.example/story",
                    destination = BrowserDestination.WEB,
                    forceIncognito = false,
                ),
            ),
            viewModel.pendingEffect.value,
        )
        viewModel.clearPendingEffect()
        assertNull(viewModel.pendingEffect.value)

        viewModel.onEvent(ShareEvent.OpenInReader)
        assertEquals(
            ShareEffect.LaunchRequest(
                LiteAppLaunchRequest(
                    url = "https://article.example/story",
                    destination = BrowserDestination.READER,
                    forceIncognito = false,
                ),
            ),
            viewModel.pendingEffect.value,
        )
        viewModel.clearPendingEffect()
        assertNull(viewModel.pendingEffect.value)

        viewModel.onEvent(ShareEvent.OpenSystemShare)
        assertEquals(ShareEffect.LaunchSystemShare(rawText), viewModel.pendingEffect.value)
        viewModel.clearPendingEffect()
        assertNull(viewModel.pendingEffect.value)

        viewModel.onEvent(ShareEvent.Dismiss)
        assertEquals(ShareEffect.Finish, viewModel.pendingEffect.value)
        viewModel.clearPendingEffect()
        assertNull(viewModel.pendingEffect.value)
        advanceUntilIdle()
    }
}
