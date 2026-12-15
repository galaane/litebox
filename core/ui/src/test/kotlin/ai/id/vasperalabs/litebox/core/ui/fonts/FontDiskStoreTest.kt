package ai.id.vasperalabs.litebox.core.ui.fonts

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicInteger

class FontDiskStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun clearCacheBefore() {
        FontDiskStore.clearFontFamilyCache()
    }

    @After
    fun clearCacheAfter() {
        FontDiskStore.clearFontFamilyCache()
    }

    @Test
    fun listInstalledFonts_filtersExtensionsSizeAndSortsDisplayNames() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("files")
        val fontsDir = File(filesDir, "fonts").apply { mkdirs() }

        val lora = File(fontsDir, "Lora_Bold.otf").apply { writeBytes(byteArrayOf(0x4F, 0x54, 0x54, 0x4F)) }
        val inter = File(fontsDir, "Inter-Regular.ttf").apply { writeBytes(byteArrayOf(0x00, 0x01, 0x00, 0x00)) }
        File(fontsDir, "empty.ttf").apply { createNewFile() }
        File(fontsDir, "readme.txt").apply { writeText("not a font") }
        File(fontsDir, "huge.ttf").apply {
            RandomAccessFile(this, "rw").use { it.setLength(FontDiskStore.MAX_FONT_BYTES + 1L) }
        }
        File(fontsDir, "nested").mkdirs()

        val installed = FontDiskStore.listInstalledFonts(filesDir, dispatcher)

        assertEquals(
            listOf(
                InstalledFont(
                    fileName = "Inter-Regular.ttf",
                    displayName = "Inter Regular",
                    canonicalPath = inter.canonicalPath,
                ),
                InstalledFont(
                    fileName = "Lora_Bold.otf",
                    displayName = "Lora Bold",
                    canonicalPath = lora.canonicalPath,
                ),
            ),
            installed,
        )
    }

    @Test
    fun resolveValidFontFileOrNull_traversalOutsideFontsOrMissing_returnsNull() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val rootDir = tempFolder.newFolder("app")
        val filesDir = File(rootDir, "files").apply { mkdirs() }
        val fontsDir = File(filesDir, "fonts").apply { mkdirs() }

        val validFont = File(fontsDir, "Roboto-Regular.ttf").apply {
            writeBytes(byteArrayOf(0x00, 0x01, 0x00, 0x00))
        }
        val outsideRootFont = File(rootDir, "secrets.ttf").apply {
            writeBytes(byteArrayOf(0x00, 0x01))
        }
        val outsideFilesFont = File(filesDir, "sibling.ttf").apply {
            writeBytes(byteArrayOf(0x00, 0x01))
        }
        val wrongExtension = File(fontsDir, "index.json").apply {
            writeText("{}")
        }
        val emptyFont = File(fontsDir, "empty.otf").apply {
            createNewFile()
        }

        assertEquals(
            validFont.canonicalFile,
            FontDiskStore.resolveValidFontFileOrNull(filesDir, validFont.canonicalPath, dispatcher),
        )
        assertNull(FontDiskStore.resolveValidFontFileOrNull(filesDir, null, dispatcher))
        assertNull(FontDiskStore.resolveValidFontFileOrNull(filesDir, "   ", dispatcher))
        assertNull(FontDiskStore.resolveValidFontFileOrNull(filesDir, "../secrets.ttf", dispatcher))
        assertNull(
            FontDiskStore.resolveValidFontFileOrNull(
                filesDir,
                File(fontsDir, "../sibling.ttf").path,
                dispatcher,
            ),
        )
        assertNull(FontDiskStore.resolveValidFontFileOrNull(filesDir, outsideRootFont.canonicalPath, dispatcher))
        assertNull(FontDiskStore.resolveValidFontFileOrNull(filesDir, outsideFilesFont.canonicalPath, dispatcher))
        assertNull(FontDiskStore.resolveValidFontFileOrNull(filesDir, wrongExtension.canonicalPath, dispatcher))
        assertNull(FontDiskStore.resolveValidFontFileOrNull(filesDir, emptyFont.canonicalPath, dispatcher))

        validFont.delete()
        assertNull(FontDiskStore.resolveValidFontFileOrNull(filesDir, validFont.canonicalPath, dispatcher))
    }

    @Test
    fun loadFontFamily_cachesByFileStatsAndEvictsBeyondMaxEntries() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fontsDir = tempFolder.newFolder("cached-fonts")
        val decodeCalls = AtomicInteger(0)

        val fontFiles = (1..(FontDiskStore.MAX_FONT_FAMILY_CACHE_ENTRIES + 2)).map { idx ->
            File(fontsDir, "Font$idx.ttf").apply {
                writeBytes(byteArrayOf(0x00, 0x01, idx.toByte(), 0x00))
                setLastModified(10_000L + idx * 1000L)
            }
        }
        val firstFile = fontFiles.first()
        val firstFamily = FontFamily(Font(1))
        val updatedFamily = FontFamily(Font(999))

        // First load decodes; repeat load with identical stats hits cache.
        val loaded1 = FontDiskStore.loadFontFamily(firstFile.canonicalPath, dispatcher) {
            decodeCalls.incrementAndGet()
            firstFamily
        }
        val loaded2 = FontDiskStore.loadFontFamily(firstFile.canonicalPath, dispatcher) {
            decodeCalls.incrementAndGet()
            firstFamily
        }
        assertEquals(1, decodeCalls.get())
        assertSame(loaded1, loaded2)
        assertSame(firstFamily, FontDiskStore.peekCachedFontFamily(firstFile.canonicalPath))

        // Changing length/lastModified invalidates key and reloads.
        firstFile.writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x04))
        firstFile.setLastModified(999_000L)
        val reloaded = FontDiskStore.loadFontFamily(firstFile.canonicalPath, dispatcher) {
            decodeCalls.incrementAndGet()
            updatedFamily
        }
        assertEquals(2, decodeCalls.get())
        assertSame(updatedFamily, reloaded)
        assertSame(updatedFamily, FontDiskStore.peekCachedFontFamily(firstFile.canonicalPath))

        // Filling past MAX_FONT_FAMILY_CACHE_ENTRIES evicts the LRU entry and removes it from peek.
        val evictedVictim = fontFiles[1]
        FontDiskStore.loadFontFamily(evictedVictim.canonicalPath, dispatcher) { FontFamily(Font(2)) }
        assertNotNull(FontDiskStore.peekCachedFontFamily(evictedVictim.canonicalPath))
        for (i in 2 until fontFiles.size) {
            val file = fontFiles[i]
            FontDiskStore.loadFontFamily(file.canonicalPath, dispatcher) { FontFamily(Font(i + 10)) }
        }
        assertNull(FontDiskStore.peekCachedFontFamily(evictedVictim.canonicalPath))
    }

    @Test
    fun loadFontFamily_missingEmptyOrLoaderError_returnsDefaultWithoutCaching() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dir = tempFolder.newFolder("bad-fonts")
        val missing = File(dir, "missing.ttf")
        val empty = File(dir, "empty.ttf").apply { createNewFile() }
        val corrupt = File(dir, "corrupt.ttf").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        assertSame(FontFamily.Default, FontDiskStore.loadFontFamily("", dispatcher) { FontFamily.SansSerif })
        assertSame(
            FontFamily.Default,
            FontDiskStore.loadFontFamily(missing.canonicalPath, dispatcher) { FontFamily.SansSerif },
        )
        assertSame(
            FontFamily.Default,
            FontDiskStore.loadFontFamily(empty.canonicalPath, dispatcher) { FontFamily.SansSerif },
        )
        assertSame(
            FontFamily.Default,
            FontDiskStore.loadFontFamily(corrupt.canonicalPath, dispatcher) {
                error("corrupt font bytes")
            },
        )
        assertNull(FontDiskStore.peekCachedFontFamily(corrupt.canonicalPath))
    }
}
