package ai.id.vasperalabs.litebox.core.webview

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.litebox_core.sanitizeFilename
import java.util.Base64

class DataUriDecoderTest {
    @Test
    fun decode_base64AndPercentEncoded_decodesBytesAndExtension() {
        val rawBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val base64Payload = Base64.getEncoder().encodeToString(rawBytes)
        val nowMs = 1_765_180_800_000L // 2025-12-08T08:00:00Z

        val pngResult = DataUriDecoder.decode(
            dataUri = "data:image/png;base64,$base64Payload",
            nowMs = nowMs,
            sanitizeFilename = ::sanitizeFilename,
        )
        assertTrue(pngResult.isSuccess)
        val pngDecoded = pngResult.getOrThrow()
        assertArrayEquals(rawBytes, pngDecoded.bytes)
        assertEquals("image/png", pngDecoded.mimeType)
        assertTrue(pngDecoded.suggestedFilename.startsWith("LiteBox-"))
        assertTrue(pngDecoded.suggestedFilename.endsWith(".png"))

        val textResult = DataUriDecoder.decode(
            dataUri = "data:text/plain;charset=utf-8,Hello%20World",
            nowMs = nowMs,
            sanitizeFilename = ::sanitizeFilename,
        )
        assertTrue(textResult.isSuccess)
        val textDecoded = textResult.getOrThrow()
        assertEquals("Hello World", textDecoded.bytes.decodeToString())
        assertEquals("text/plain", textDecoded.mimeType)
        assertTrue(textDecoded.suggestedFilename.endsWith(".txt"))

        assertEquals("bin", DataUriDecoder.extensionForMimeType("application/"))
        assertEquals("bin", DataUriDecoder.extensionForMimeType("application/octet-stream"))
        assertEquals("bin", DataUriDecoder.extensionForMimeType(""))
        assertEquals("jpg", DataUriDecoder.extensionForMimeType("image/jpeg"))
        assertEquals("js", DataUriDecoder.extensionForMimeType("application/javascript"))
    }

    @Test
    fun decode_malformedOrOversizedPayload_returnsFailure() {
        assertTrue(DataUriDecoder.decode("https://example.com/file.png", sanitizeFilename = ::sanitizeFilename).isFailure)
        assertTrue(DataUriDecoder.decode("data:image/png;base64", sanitizeFilename = ::sanitizeFilename).isFailure)
        assertTrue(DataUriDecoder.decode("data:text/plain,", sanitizeFilename = ::sanitizeFilename).isFailure)
        assertTrue(DataUriDecoder.decode("data:text/plain;base64,not!valid@base64#", sanitizeFilename = ::sanitizeFilename).isFailure)

        val oversizedBytes = ByteArray((DataUriDecoder.MAX_DECODED_BYTES + 1L).toInt()) { 'A'.code.toByte() }
        val oversizedBase64 = Base64.getEncoder().encodeToString(oversizedBytes)
        val oversizedBase64Result = DataUriDecoder.decode(
            dataUri = "data:application/octet-stream;base64,$oversizedBase64",
            sanitizeFilename = ::sanitizeFilename,
        )
        assertTrue("Expected failure for >32 MiB base64 payload", oversizedBase64Result.isFailure)

        val oversizedTextPayload = "A".repeat((DataUriDecoder.MAX_DECODED_BYTES + 1L).toInt())
        val oversizedTextResult = DataUriDecoder.decode(
            dataUri = "data:text/plain,$oversizedTextPayload",
            sanitizeFilename = ::sanitizeFilename,
        )
        assertTrue("Expected failure for >32 MiB percent payload", oversizedTextResult.isFailure)
    }
}
