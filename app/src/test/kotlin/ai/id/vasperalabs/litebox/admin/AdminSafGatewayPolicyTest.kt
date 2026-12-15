package ai.id.vasperalabs.litebox.admin

import ai.id.vasperalabs.litebox.core.ui.icons.LiteAppIconStore
import ai.id.vasperalabs.litebox.core.domain.userscripts.UserScriptDiskStore
import ai.id.vasperalabs.litebox.icons.IconPngDecoder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.charset.CharacterCodingException

class AdminSafGatewayPolicyTest {
    @Test
    fun isAllowedContentUri_acceptsContentSchemeAndRejectsFileOrHttp() {
        assertFalse(AndroidUserScriptTransferGateway.isAllowedContentUri(null))
        assertFalse(AndroidBackupArchiveGateway.isAllowedContentUri(null))

        val validContentUris = listOf(
            "content://com.android.providers.downloads/document/42",
            "content://com.android.externalstorage.documents/document/primary%3Ascroll.user.js",
            "content://ai.id.vasperalabs.litebox.provider/userscripts/demo.user.js",
        )
        for (uri in validContentUris) {
            assertTrue("Expected UserScript gateway to allow $uri", AndroidUserScriptTransferGateway.isAllowedContentUriString(uri))
            assertTrue("Expected Backup gateway to allow $uri", AndroidBackupArchiveGateway.isAllowedContentUriString(uri))
        }

        val disallowedUris = listOf(
            null,
            "",
            "   ",
            "file:///sdcard/Download/script.user.js",
            "http://127.0.0.1:8080/script.user.js",
            "https://example.com/script.user.js",
            "javascript:alert(1)",
            "data:text/javascript,alert(1)",
            "content:opaque-without-authority",
            "content://bad\nuri",
        )
        for (uri in disallowedUris) {
            assertFalse("Expected UserScript gateway to reject $uri", AndroidUserScriptTransferGateway.isAllowedContentUriString(uri))
            assertFalse("Expected Backup gateway to reject $uri", AndroidBackupArchiveGateway.isAllowedContentUriString(uri))
        }
    }

    @Test
    fun readBoundedUtf8Text_acceptsUnder1MiBAndRejectsEmptyOversizedOrInvalidUtf8Bytes() {
        val sample = "// ==UserScript==\n// @name Clean Test\n// @grant none\n// ==/UserScript==\nconsole.log('✓');\n"
        val decoded = AndroidUserScriptTransferGateway.readBoundedUtf8Text(
            ByteArrayInputStream(sample.toByteArray(Charsets.UTF_8)),
        )
        assertEquals(sample, decoded)

        // Exact 1 MiB (1_048_576 bytes) must succeed cleanly
        val exactMaxBytes = ByteArray(UserScriptDiskStore.MAX_USERSCRIPT_BYTES.toInt()) { 'a'.code.toByte() }
        val exactMaxDecoded = AndroidUserScriptTransferGateway.readBoundedUtf8Text(
            ByteArrayInputStream(exactMaxBytes),
        )
        assertEquals(exactMaxBytes.size, exactMaxDecoded.length)

        // Empty 0-byte payload rejected
        val emptyThrew = runCatching {
            AndroidUserScriptTransferGateway.readBoundedUtf8Text(ByteArrayInputStream(ByteArray(0)))
        }.exceptionOrNull()
        assertTrue(emptyThrew is IllegalArgumentException)

        // Oversized 1_048_577-byte payload rejected before unbounded buffering
        val oversizedBytes = ByteArray(UserScriptDiskStore.MAX_USERSCRIPT_BYTES.toInt() + 1) { 'a'.code.toByte() }
        val oversizedThrew = runCatching {
            AndroidUserScriptTransferGateway.readBoundedUtf8Text(ByteArrayInputStream(oversizedBytes))
        }.exceptionOrNull()
        assertTrue(oversizedThrew is IllegalArgumentException)

        // Binary / malformed UTF-8 byte sequence rejected strictly
        val invalidUtf8 = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x01)
        val invalidThrew = runCatching {
            AndroidUserScriptTransferGateway.readBoundedUtf8Text(ByteArrayInputStream(invalidUtf8))
        }.exceptionOrNull()
        assertTrue(
            "Expected CharacterCodingException for binary UTF-8 bytes, got $invalidThrew",
            invalidThrew is CharacterCodingException,
        )
    }

    @Test
    fun readBoundedArchiveBytes_acceptsValidSizeAndRejectsEmptyOrOver16MiBCap() {
        assertEquals(16_777_268L, AndroidBackupArchiveGateway.MAX_BACKUP_ARCHIVE_BYTES)

        val validBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00)
        val readValid = AndroidBackupArchiveGateway.readBoundedArchiveBytes(ByteArrayInputStream(validBytes))
        assertArrayEquals(validBytes, readValid)

        // Exact 16_777_268-byte cap accepted
        val maxSizeBytes = ByteArray(AndroidBackupArchiveGateway.MAX_BACKUP_ARCHIVE_BYTES.toInt()) { 0x42 }
        val readMax = AndroidBackupArchiveGateway.readBoundedArchiveBytes(ByteArrayInputStream(maxSizeBytes))
        assertEquals(AndroidBackupArchiveGateway.MAX_BACKUP_ARCHIVE_BYTES.toInt(), readMax.size)

        // Empty 0-byte archive rejected
        val emptyThrew = runCatching {
            AndroidBackupArchiveGateway.readBoundedArchiveBytes(ByteArrayInputStream(ByteArray(0)))
        }.exceptionOrNull()
        assertTrue(emptyThrew is IllegalArgumentException)

        // 16_777_269-byte archive rejected cleanly
        val overCapBytes = ByteArray(AndroidBackupArchiveGateway.MAX_BACKUP_ARCHIVE_BYTES.toInt() + 1) { 0x42 }
        val overCapThrew = runCatching {
            AndroidBackupArchiveGateway.readBoundedArchiveBytes(ByteArrayInputStream(overCapBytes))
        }.exceptionOrNull()
        assertTrue(overCapThrew is IllegalArgumentException)
    }

    @Test
    fun isValidRawIconSize_enforcesNonEmptyAnd4MiBCap() {
        assertFalse(IconPngDecoder.isValidRawIconSize(ByteArray(0)))
        assertTrue(IconPngDecoder.isValidRawIconSize(byteArrayOf(0x89.toByte())))
        assertTrue(IconPngDecoder.isValidRawIconSize(ByteArray(LiteAppIconStore.MAX_ICON_BYTES.toInt())))
        assertFalse(IconPngDecoder.isValidRawIconSize(ByteArray(LiteAppIconStore.MAX_ICON_BYTES.toInt() + 1)))
    }

    @Test
    fun batchRestoreGatewayBounds_expose48MiBCumulativeCapAnd64ArchiveCap() {
        assertEquals(48L * 1024L * 1024L, AndroidBackupArchiveGateway.MAX_CUMULATIVE_RESTORE_BYTES)
        assertEquals(64, AndroidBackupArchiveGateway.MAX_BATCH_RESTORE_ARCHIVE_COUNT)
    }
}
