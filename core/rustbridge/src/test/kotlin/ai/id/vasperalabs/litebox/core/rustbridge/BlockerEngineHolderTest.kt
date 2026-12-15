package ai.id.vasperalabs.litebox.core.rustbridge

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uniffi.litebox_core.ContentBlockerEngine
import uniffi.litebox_core.LiteBoxCoreException
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class BlockerEngineHolderTest {
    @Before
    fun setUp() {
        BlockerEngineHolder.resetForTests()
        ProcessGuard.setProcessNameProviderForTests { "ai.id.vasperalabs.litebox" }
    }

    @After
    fun tearDown() {
        BlockerEngineHolder.resetForTests()
        ProcessGuard.resetForTests()
    }

    @Test
    fun getOrInit_phoenixProcess_rejectsBeforeCallingProviderOrNative() {
        ProcessGuard.setProcessNameProviderForTests { "ai.id.vasperalabs.litebox:phoenix" }
        val providerCalls = AtomicInteger(0)

        val initError = assertThrows(IllegalStateException::class.java) {
            BlockerEngineHolder.getOrInit {
                providerCalls.incrementAndGet()
                ByteArray(0)
            }
        }
        assertTrue(initError.message.orEmpty().contains(":phoenix"))

        val peekError = assertThrows(IllegalStateException::class.java) {
            BlockerEngineHolder.peekOrNull()
        }
        assertTrue(peekError.message.orEmpty().contains(":phoenix"))
        assertEquals(0, providerCalls.get())
    }

    @Test
    fun getOrInit_concurrentCallers_initializesOnceAndSharesRealEngine() {
        assertNull(BlockerEngineHolder.peekOrNull())
        val realPslBytes = readRealPslBytes()
        val providerCalls = AtomicInteger(0)
        val workerCount = 8
        val readyLatch = CountDownLatch(workerCount)
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(workerCount)
        val results = arrayOfNulls<ContentBlockerEngine>(workerCount)
        val failures = ConcurrentLinkedQueue<Throwable>()
        val executor = Executors.newFixedThreadPool(workerCount)

        try {
            repeat(workerCount) { index ->
                executor.execute {
                    try {
                        readyLatch.countDown()
                        startLatch.await()
                        results[index] = BlockerEngineHolder.getOrInit {
                            providerCalls.incrementAndGet()
                            realPslBytes
                        }
                    } catch (t: Throwable) {
                        failures.add(t)
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }

            assertTrue("Workers did not become ready in time", readyLatch.await(5, TimeUnit.SECONDS))
            startLatch.countDown()
            assertTrue("Workers did not finish in time", doneLatch.await(15, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }

        assertTrue("Unexpected worker failure: ${failures.peek()}", failures.isEmpty())
        assertEquals(1, providerCalls.get())

        val sharedEngine = checkNotNull(results[0]) { "Expected initialized ContentBlockerEngine" }
        for (engine in results) {
            assertSame(sharedEngine, engine)
        }

        val peeked = BlockerEngineHolder.peekOrNull()
        assertSame(sharedEngine, peeked)
        assertEquals("example.co.uk", sharedEngine.effectiveTldPlusOne("sub.example.co.uk"))

        BlockerEngineHolder.resetForTests()
        assertNull(BlockerEngineHolder.peekOrNull())
    }

    @Test
    fun getOrInit_invalidPslBytes_propagatesErrorWithoutCachingNullEngine() {
        assertThrows(LiteBoxCoreException.InvalidPublicSuffixList::class.java) {
            BlockerEngineHolder.getOrInit { ByteArray(0) }
        }
        assertNull(BlockerEngineHolder.peekOrNull())

        assertThrows(LiteBoxCoreException.InvalidPublicSuffixList::class.java) {
            BlockerEngineHolder.getOrInit { "// comment only\n".toByteArray() }
        }
        assertNull(BlockerEngineHolder.peekOrNull())

        val realPslBytes = readRealPslBytes()
        val engine = BlockerEngineHolder.getOrInit { realPslBytes }
        assertSame(engine, BlockerEngineHolder.peekOrNull())
        assertEquals("example.co.uk", engine.effectiveTldPlusOne("sub.example.co.uk"))
    }

    private fun readRealPslBytes(): ByteArray {
        val path = requireNotNull(System.getProperty("litebox.pslAssetPath")) {
            "litebox.pslAssetPath system property must be set"
        }
        val file = File(path)
        assertTrue("Expected PSL asset file at $path", file.isFile)
        return file.readBytes()
    }
}
