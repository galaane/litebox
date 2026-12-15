package ai.id.vasperalabs.litebox.core.rustbridge

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessGuardTest {
    @After
    fun tearDown() {
        ProcessGuard.resetForTests()
    }

    @Test
    fun isPhoenixProcess_suffixMatching_onlyAcceptsExactPhoenixSuffix() {
        assertTrue(ProcessGuard.isPhoenixProcess("ai.id.vasperalabs.litebox:phoenix"))
        assertTrue(ProcessGuard.isPhoenixProcess("ai.id.vasperalabs.litebox.debug:phoenix"))

        assertFalse(ProcessGuard.isPhoenixProcess("ai.id.vasperalabs.litebox"))
        assertFalse(ProcessGuard.isPhoenixProcess("ai.id.vasperalabs.litebox:incognito"))
        assertFalse(ProcessGuard.isPhoenixProcess("ai.id.vasperalabs.litebox:sandbox.red"))
        assertFalse(ProcessGuard.isPhoenixProcess("ai.id.vasperalabs.litebox:phoenix2"))
        assertFalse(ProcessGuard.isPhoenixProcess("phoenix"))
        assertFalse(ProcessGuard.isPhoenixProcess("ai.id.vasperalabs.litebox.phoenix"))
        assertFalse(ProcessGuard.isPhoenixProcess(""))
    }

    @Test
    fun requireNonPhoenix_phoenixAndBrowserProcesses_enforcesIsolation() {
        ProcessGuard.setProcessNameProviderForTests { "ai.id.vasperalabs.litebox:phoenix" }
        assertTrue(ProcessGuard.isCurrentProcessPhoenix())

        val error = assertThrows(IllegalStateException::class.java) {
            ProcessGuard.requireNonPhoenix("ExtractArticle")
        }
        val message = error.message.orEmpty()
        assertTrue("Expected operation name in message, got: $message", message.contains("ExtractArticle"))
        assertTrue("Expected :phoenix in message, got: $message", message.contains(":phoenix"))

        ProcessGuard.setProcessNameProviderForTests { "ai.id.vasperalabs.litebox:sandbox.blue" }
        assertFalse(ProcessGuard.isCurrentProcessPhoenix())
        ProcessGuard.requireNonPhoenix("ExtractArticle")

        ProcessGuard.resetForTests()
    }
}
