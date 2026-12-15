package ai.id.vasperalabs.litebox.admin

import ai.id.vasperalabs.litebox.core.model.UserAgentConfigBackup
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.charset.CharacterCodingException

class AndroidUserAgentConfigTransferGatewayTest {
    @Test
    fun isAllowedContentUriString_acceptsContentSchemeAndRejectsDisallowedSchemes() {
        assertFalse(AndroidUserAgentConfigTransferGateway.isAllowedContentUri(null))

        val validUris = listOf(
            "content://com.android.providers.downloads/document/99",
            "content://com.android.externalstorage.documents/document/primary%3Alitebox-user-agents-backup.json",
        )
        for (uri in validUris) {
            assertTrue(
                "Expected $uri to be allowed",
                AndroidUserAgentConfigTransferGateway.isAllowedContentUriString(uri),
            )
        }

        val disallowedUris = listOf(
            null,
            "",
            "   ",
            "file:///sdcard/Download/litebox-user-agents-backup.json",
            "http://127.0.0.1:8080/backup.json",
            "https://example.com/backup.json",
            "javascript:alert(1)",
            "data:application/json,{}",
            "content:opaque-no-authority",
            "content://bad\nuri",
        )
        for (uri in disallowedUris) {
            assertFalse(
                "Expected $uri to be rejected",
                AndroidUserAgentConfigTransferGateway.isAllowedContentUriString(uri),
            )
        }
    }

    @Test
    fun readBoundedUtf8Json_acceptsUpTo1MiBAndRejectsEmptyOversizedOrInvalidUtf8() {
        val sampleJson = """{"schema_version":1,"note":"✓"}"""
        val decoded = AndroidUserAgentConfigTransferGateway.readBoundedUtf8Json(
            ByteArrayInputStream(sampleJson.toByteArray(Charsets.UTF_8)),
        )
        assertEquals(sampleJson, decoded)

        val exactMaxBytes = ByteArray(UserAgentConfigBackup.MAX_BACKUP_BYTES) { 'a'.code.toByte() }
        val exactMaxDecoded = AndroidUserAgentConfigTransferGateway.readBoundedUtf8Json(
            ByteArrayInputStream(exactMaxBytes),
        )
        assertEquals(UserAgentConfigBackup.MAX_BACKUP_BYTES, exactMaxDecoded.length)

        val emptyThrew = runCatching {
            AndroidUserAgentConfigTransferGateway.readBoundedUtf8Json(ByteArrayInputStream(ByteArray(0)))
        }.exceptionOrNull()
        assertTrue(emptyThrew is IllegalArgumentException)

        val oversizedBytes = ByteArray(UserAgentConfigBackup.MAX_BACKUP_BYTES + 1) { 'a'.code.toByte() }
        val oversizedThrew = runCatching {
            AndroidUserAgentConfigTransferGateway.readBoundedUtf8Json(ByteArrayInputStream(oversizedBytes))
        }.exceptionOrNull()
        assertTrue(oversizedThrew is IllegalArgumentException)

        val invalidUtf8 = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x01)
        val invalidThrew = runCatching {
            AndroidUserAgentConfigTransferGateway.readBoundedUtf8Json(ByteArrayInputStream(invalidUtf8))
        }.exceptionOrNull()
        assertTrue(
            "Expected CharacterCodingException for malformed UTF-8, got $invalidThrew",
            invalidThrew is CharacterCodingException,
        )
    }

    @Test
    fun validateExportPayload_acceptsValidUpTo1MiBAndRejectsBlankOrOversizedUtf8() {
        val sampleJson = """{"schema_version":1}"""
        val validated = AndroidUserAgentConfigTransferGateway.validateExportPayload(sampleJson)
        assertArrayEquals(sampleJson.toByteArray(Charsets.UTF_8), validated)

        val exactMaxAscii = "a".repeat(UserAgentConfigBackup.MAX_BACKUP_BYTES)
        assertEquals(
            UserAgentConfigBackup.MAX_BACKUP_BYTES,
            AndroidUserAgentConfigTransferGateway.validateExportPayload(exactMaxAscii).size,
        )

        val blankInputs = listOf("", "   \n\t  ")
        for (blank in blankInputs) {
            val threw = runCatching {
                AndroidUserAgentConfigTransferGateway.validateExportPayload(blank)
            }.exceptionOrNull()
            assertTrue("Expected IllegalArgumentException for blank payload", threw is IllegalArgumentException)
        }

        val oversizedAscii = "a".repeat(UserAgentConfigBackup.MAX_BACKUP_BYTES + 1)
        val oversizedAsciiThrew = runCatching {
            AndroidUserAgentConfigTransferGateway.validateExportPayload(oversizedAscii)
        }.exceptionOrNull()
        assertTrue(oversizedAsciiThrew is IllegalArgumentException)

        // 2-byte UTF-8 character: char length < 1 MiB, UTF-8 byte length > 1 MiB
        val multiByteCharCount = (UserAgentConfigBackup.MAX_BACKUP_BYTES / 2) + 1
        val oversizedMultiByte = "é".repeat(multiByteCharCount)
        assertTrue(oversizedMultiByte.length < UserAgentConfigBackup.MAX_BACKUP_BYTES)
        val multiByteThrew = runCatching {
            AndroidUserAgentConfigTransferGateway.validateExportPayload(oversizedMultiByte)
        }.exceptionOrNull()
        assertTrue(multiByteThrew is IllegalArgumentException)
    }
}
