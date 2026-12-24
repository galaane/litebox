package com.galaane.litebox.core.rustbridge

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
        assertTrue(ProcessGuard.isPhoenixProcess("com.galaane.litebox:phoenix"))
        assertTrue(ProcessGuard.isPhoenixProcess("com.galaane.litebox.debug:phoenix"))

        assertFalse(ProcessGuard.isPhoenixProcess("com.galaane.litebox"))
        assertFalse(ProcessGuard.isPhoenixProcess("com.galaane.litebox:incognito"))
        assertFalse(ProcessGuard.isPhoenixProcess("com.galaane.litebox:sandbox.red"))
        assertFalse(ProcessGuard.isPhoenixProcess("com.galaane.litebox:phoenix2"))
        assertFalse(ProcessGuard.isPhoenixProcess("phoenix"))
        assertFalse(ProcessGuard.isPhoenixProcess("com.galaane.litebox.phoenix"))
        assertFalse(ProcessGuard.isPhoenixProcess(""))
    }

    @Test
    fun requireNonPhoenix_phoenixAndBrowserProcesses_enforcesIsolation() {
        ProcessGuard.setProcessNameProviderForTests { "com.galaane.litebox:phoenix" }
        assertTrue(ProcessGuard.isCurrentProcessPhoenix())

        val error = assertThrows(IllegalStateException::class.java) {
            ProcessGuard.requireNonPhoenix("ExtractArticle")
        }
        val message = error.message.orEmpty()
        assertTrue("Expected operation name in message, got: $message", message.contains("ExtractArticle"))
        assertTrue("Expected :phoenix in message, got: $message", message.contains(":phoenix"))

        ProcessGuard.setProcessNameProviderForTests { "com.galaane.litebox:sandbox.blue" }
        assertFalse(ProcessGuard.isCurrentProcessPhoenix())
        ProcessGuard.requireNonPhoenix("ExtractArticle")

        ProcessGuard.resetForTests()
    }
}
