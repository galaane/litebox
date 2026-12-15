package ai.id.vasperalabs.litebox.feature.shortcuts

import coil3.ImageLoader
import ai.id.vasperalabs.litebox.core.model.LiteApp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class AppShortcutsHelperTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun resolveExistingIconFile_dispatchesOntoIoDispatcher() = runTest {
        val filesDir = tempFolder.newFolder("shortcut-files")
        val validIcon = File(filesDir, "icons/news-1.png").apply {
            parentFile!!.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        File(filesDir, "icons/empty-1.png").apply {
            parentFile!!.mkdirs()
            writeBytes(byteArrayOf())
        }

        val delegate = StandardTestDispatcher(testScheduler)
        var dispatchCount = 0
        val recordingDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                dispatchCount += 1
                delegate.dispatch(context, block)
            }
        }

        val helper = AppShortcutsHelper(
            iconGenerator = ShortcutIconGenerator(imageLoader = fakeImageLoader()),
            launchIntentProvider = ShortcutLaunchIntentProvider { error("Not invoked") },
            ioDispatcher = recordingDispatcher,
        )

        val resolved = helper.resolveExistingIconFile(filesDir, "news-1")
        assertTrue(dispatchCount >= 1)
        assertEquals(validIcon.canonicalFile, resolved)

        val missing = helper.resolveExistingIconFile(filesDir, "missing-1")
        assertNull(missing)

        val empty = helper.resolveExistingIconFile(filesDir, "empty-1")
        assertNull(empty)
        assertTrue(dispatchCount >= 3)
    }

    @Test
    fun resolveLabel_blankFields_returnsLiteAppFallback() {
        val helper = AppShortcutsHelper(
            iconGenerator = ShortcutIconGenerator(imageLoader = fakeImageLoader()),
            launchIntentProvider = ShortcutLaunchIntentProvider { error("Not invoked") },
        )

        assertEquals(
            "Lite App",
            helper.resolveLabel(
                LiteApp(
                    key = "   ",
                    name = "  \t ",
                    startUrl = "",
                ),
            ),
        )
        assertEquals(
            "app-key",
            helper.resolveLabel(
                LiteApp(
                    key = " app-key ",
                    name = "",
                    startUrl = "   ",
                ),
            ),
        )
        assertEquals(
            "https://example.com",
            helper.resolveLabel(
                LiteApp(
                    key = "app-key",
                    name = " ",
                    startUrl = " https://example.com ",
                ),
            ),
        )
        assertEquals(
            "My App",
            helper.resolveLabel(
                LiteApp(
                    key = "app-key",
                    name = " My App ",
                    startUrl = "https://example.com",
                ),
            ),
        )
    }

    private fun fakeImageLoader(): ImageLoader =
        Proxy.newProxyInstance(
            ImageLoader::class.java.classLoader,
            arrayOf(ImageLoader::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "equals" -> false
                "hashCode" -> 0
                "toString" -> "FakeImageLoader"
                else -> throw UnsupportedOperationException("Unexpected call: ${method.name}")
            }
        } as ImageLoader
}
