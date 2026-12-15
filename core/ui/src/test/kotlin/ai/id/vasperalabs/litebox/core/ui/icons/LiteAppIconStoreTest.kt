package ai.id.vasperalabs.litebox.core.ui.icons

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LiteAppIconStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val validPngHeader = byteArrayOf(
        0x89.toByte(),
        0x50,
        0x4E,
        0x47,
        0x0D,
        0x0A,
        0x1A,
        0x0A,
    )

    @Test
    fun resolveIconFile_validKey_returnsCanonicalIconsChild() {
        val filesDir = tempFolder.newFolder("files")
        val resolved = LiteAppIconStore.resolveIconFile(filesDir, "example-12345678")
        val expected = File(File(filesDir.canonicalFile, "icons"), "example-12345678.png")
        assertEquals(expected, resolved)
    }

    @Test
    fun resolveIconFile_traversalReservedOrControlKeys_returnsNull() {
        val filesDir = tempFolder.newFolder("files")
        val invalidKeys = listOf(
            "../evil",
            "a/b",
            "a\\b",
            ".hidden",
            "DEFAULT",
            "",
            "bad\u0000key",
        )
        for (key in invalidKeys) {
            assertNull("Expected null for key '$key'", LiteAppIconStore.resolveIconFile(filesDir, key))
        }
    }

    @Test
    fun existingIconFileOrNull_missingEmptyAndPopulatedFile_returnsFileOnlyWhenNonEmpty() {
        val filesDir = tempFolder.newFolder("files")
        val key = "github-abcdef01"

        assertNull(LiteAppIconStore.existingIconFileOrNull(filesDir, key))

        val target = LiteAppIconStore.resolveIconFile(filesDir, key)!!
        target.parentFile!!.mkdirs()
        target.createNewFile()
        assertEquals(0L, target.length())
        assertNull(LiteAppIconStore.existingIconFileOrNull(filesDir, key))

        target.writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
        assertEquals(target, LiteAppIconStore.existingIconFileOrNull(filesDir, key))
    }

    @Test
    fun writeIconPng_validPng_writesAtomicallyAndReturnsInfo() = runTest {
        val filesDir = tempFolder.newFolder("files")
        val key = "example-12345678"
        val firstPayload = validPngHeader + byteArrayOf(1, 2, 3, 4)

        val firstWrite = LiteAppIconStore.writeIconPng(filesDir, key, firstPayload)
        assertTrue(firstWrite.isSuccess)
        val firstInfo = firstWrite.getOrThrow()
        assertTrue(firstInfo.lastModifiedMs > 0L)
        assertArrayEquals(firstPayload, firstInfo.file.readBytes())

        val existingInfo = LiteAppIconStore.existingIconInfoOrNull(filesDir, key)
        assertNotNull(existingInfo)
        assertEquals(firstInfo.file, existingInfo!!.file)
        assertEquals(firstInfo.lastModifiedMs, existingInfo.lastModifiedMs)

        val iconsDir = File(filesDir.canonicalFile, "icons")
        val leftovers = iconsDir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
        assertTrue("Unexpected .tmp files left behind: $leftovers", leftovers.isEmpty())

        val secondPayload = validPngHeader + byteArrayOf(9, 8, 7, 6, 5)
        val secondWrite = LiteAppIconStore.writeIconPng(filesDir, key, secondPayload)
        assertTrue(secondWrite.isSuccess)
        val secondInfo = secondWrite.getOrThrow()
        assertEquals(firstInfo.file, secondInfo.file)
        assertTrue(secondInfo.lastModifiedMs > firstInfo.lastModifiedMs)
        assertEquals(
            secondInfo.lastModifiedMs,
            LiteAppIconStore.existingIconInfoOrNull(filesDir, key)!!.lastModifiedMs,
        )
        assertArrayEquals(secondPayload, secondInfo.file.readBytes())

        val deletedFirst = LiteAppIconStore.deleteIcon(filesDir, key)
        assertTrue(deletedFirst.isSuccess)
        assertTrue(deletedFirst.getOrThrow())
        assertNull(LiteAppIconStore.existingIconInfoOrNull(filesDir, key))

        val deletedSecond = LiteAppIconStore.deleteIcon(filesDir, key)
        assertTrue(deletedSecond.isSuccess)
        assertFalse(deletedSecond.getOrThrow())
    }

    @Test
    fun writeIconPng_sameTickOrFuturePriorMtime_bumpsMonotonicallyAndMatchesDisk() = runTest {
        val filesDir = tempFolder.newFolder("files")
        val key = "monotonic-1234"
        val firstPayload = validPngHeader + byteArrayOf(1, 2, 3)
        val secondPayload = validPngHeader + byteArrayOf(4, 5, 6)

        val firstInfo = LiteAppIconStore.writeIconPng(filesDir, key, firstPayload).getOrThrow()
        val futurePriorMs = System.currentTimeMillis() + 5_000L
        assertTrue(firstInfo.file.setLastModified(futurePriorMs))
        val recordedPriorMs = firstInfo.file.lastModified()

        val secondInfo = LiteAppIconStore.writeIconPng(filesDir, key, secondPayload).getOrThrow()
        assertTrue(secondInfo.lastModifiedMs > recordedPriorMs)
        assertEquals(
            secondInfo.lastModifiedMs,
            LiteAppIconStore.existingIconInfoOrNull(filesDir, key)!!.lastModifiedMs,
        )
        assertArrayEquals(secondPayload, secondInfo.file.readBytes())
    }

    @Test
    fun writeIconPng_invalidHeaderOversizedOrUnsafeKey_failsWithoutOverwritingExisting() = runTest {
        val filesDir = tempFolder.newFolder("files")
        val key = "example-12345678"
        val originalPayload = validPngHeader + byteArrayOf(42, 43, 44)

        val initial = LiteAppIconStore.writeIconPng(filesDir, key, originalPayload)
        assertTrue(initial.isSuccess)
        val targetFile = initial.getOrThrow().file

        val nonPngHeader = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0, 0, 0)
        assertTrue(LiteAppIconStore.writeIconPng(filesDir, key, nonPngHeader).isFailure)

        assertTrue(LiteAppIconStore.writeIconPng(filesDir, key, ByteArray(0)).isFailure)

        val oversized = ByteArray(LiteAppIconStore.MAX_ICON_BYTES.toInt() + 1)
        validPngHeader.copyInto(oversized)
        assertTrue(LiteAppIconStore.writeIconPng(filesDir, key, oversized).isFailure)

        assertTrue(LiteAppIconStore.writeIconPng(filesDir, "../evil", originalPayload).isFailure)
        assertTrue(LiteAppIconStore.writeIconPng(filesDir, "DEFAULT", originalPayload).isFailure)

        assertArrayEquals(originalPayload, targetFile.readBytes())
    }
}
