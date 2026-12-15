package ai.id.vasperalabs.litebox.core.webview

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Principal
import java.security.PublicKey
import java.security.cert.X509Certificate
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import javax.security.auth.x500.X500Principal

class SslErrorPolicyTest {
    private val hexRegex = Regex("^[0-9a-f]{64}$")

    @Test
    fun extractSpkiSha256Hex_validAndNullCert_returns64HexOrNull() {
        val keyPair1 = generateRsaPublicKey()
        val keyPair2 = generateRsaPublicKey()
        val cert1 = FakeX509Certificate(keyPair1, subjectCn = "example.com", issuerCn = "Test CA")
        val cert2 = FakeX509Certificate(keyPair2, subjectCn = "example.com", issuerCn = "Test CA")

        val spki1 = SslErrorPolicy.extractSpkiSha256Hex(cert1)
        val spki2 = SslErrorPolicy.extractSpkiSha256Hex(cert2)

        assertNotNull(spki1)
        assertNotNull(spki2)
        assertTrue("Expected 64 lowercase hex chars, got $spki1", hexRegex.matches(spki1!!))
        assertTrue("Expected 64 lowercase hex chars, got $spki2", hexRegex.matches(spki2!!))
        assertNotEquals(spki1, spki2)

        val expectedDigest = MessageDigest.getInstance("SHA-256")
            .digest(keyPair1.encoded)
            .joinToString("") { "%02x".format(Locale.US, it) }
        assertEquals(expectedDigest, spki1)

        assertNull(SslErrorPolicy.extractSpkiSha256Hex(null))

        val info = SslErrorPolicy.buildCertificateInfo(
            primaryError = 3,
            url = "https://Bad.Example.com:8443/login",
            certificate = cert1,
        )
        assertEquals(3, info.primaryError)
        assertEquals("https://Bad.Example.com:8443/login", info.failingUrl)
        assertEquals("bad.example.com", info.host)
        assertEquals(spki1, info.spkiSha256Hex)
        assertEquals("example.com", info.issuedToCn)
        assertEquals("Test CA", info.issuedByCn)
    }

    @Test
    fun validateTtlSeconds_validAndForbiddenBounds_rejectsPermanentAndZero() {
        assertEquals(1L, SslErrorPolicy.validateTtlSeconds(1L))
        assertEquals(10_800L, SslErrorPolicy.validateTtlSeconds(10_800L))
        assertEquals(604_800L, SslErrorPolicy.validateTtlSeconds(604_800L))

        assertNull(SslErrorPolicy.validateTtlSeconds(-1L))
        assertNull(SslErrorPolicy.validateTtlSeconds(0L))
        assertNull(SslErrorPolicy.validateTtlSeconds(604_801L))
    }

    @Test
    fun inMemorySslOverrideRepository_pinsHostAndSpkiExpiresAndClearsOnTeardown() = runTest {
        val repo = InMemorySslOverrideRepository()
        val spki1 = SslErrorPolicy.extractSpkiSha256Hex(FakeX509Certificate(generateRsaPublicKey()))!!
        val spki2 = SslErrorPolicy.extractSpkiSha256Hex(FakeX509Certificate(generateRsaPublicKey()))!!
        val nowMs = 1_700_000_000_000L

        repo.grantOverride(
            host = "Example.COM",
            spkiSha256Hex = spki1.uppercase(Locale.US),
            ttlSeconds = 60L,
            nowMs = nowMs,
        )

        // Exact (host, spki) allowed before expiry
        assertTrue(repo.isAllowed("example.com", spki1, nowMs + 1_000L))
        assertTrue(
            SslErrorPolicy.evaluateStoredOverride(
                info = SslErrorPolicy.buildCertificateInfo(
                    primaryError = 3,
                    url = "https://example.com/path",
                    certificate = FakeX509Certificate(generateRsaPublicKey()),
                ).copy(spkiSha256Hex = spki1),
                overrideRepo = repo,
                nowMs = nowMs + 1_000L,
            ),
        )
        assertFalse(
            SslErrorPolicy.evaluateStoredOverride(
                info = SslCertificateInfo(
                    primaryError = 3,
                    failingUrl = "https://example.com/path",
                    host = "example.com",
                    spkiSha256Hex = null,
                    issuedToCn = null,
                    issuedByCn = null,
                    validNotBeforeMs = null,
                    validNotAfterMs = null,
                ),
                overrideRepo = repo,
                nowMs = nowMs + 1_000L,
            ),
        )
        // Different SPKI on same host denied
        assertFalse(repo.isAllowed("example.com", spki2, nowMs + 1_000L))
        // Same SPKI on different host denied
        assertFalse(repo.isAllowed("other.example.com", spki1, nowMs + 1_000L))
        // Expired entry denied
        assertFalse(repo.isAllowed("example.com", spki1, nowMs + 60_000L))
        assertFalse(repo.isAllowed("example.com", spki1, nowMs + 60_001L))

        // Invalid TTL / SPKI rejected
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                repo.grantOverride("example.com", spki1, -1L, nowMs)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                repo.grantOverride("example.com", spki1, 0L, nowMs)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                repo.grantOverride("example.com", spki1, 604_801L, nowMs)
            }
        }

        // MAX_STORED_OVERRIDES = 64 cap enforced
        repo.clearSessionOverrides()
        for (i in 0 until 70) {
            repo.grantOverride(
                host = "host-$i.example.com",
                spkiSha256Hex = spki1,
                ttlSeconds = 600L + i,
                nowMs = nowMs,
            )
        }
        for (i in 0 until 6) {
            assertFalse("Expected oldest host-$i to be evicted", repo.isAllowed("host-$i.example.com", spki1, nowMs + 1_000L))
        }
        for (i in 6 until 70) {
            assertTrue("Expected newer host-$i to be retained", repo.isAllowed("host-$i.example.com", spki1, nowMs + 1_000L))
        }

        // clearSessionOverrides wipes all entries
        repo.clearSessionOverrides()
        assertFalse(repo.isAllowed("host-69.example.com", spki1, nowMs + 1_000L))
    }

    @Test
    fun inMemorySslOverrideRepository_shorterTtlAtCapacity_retainsNewOverrideAndCapsAt64() = runTest {
        val repo = InMemorySslOverrideRepository()
        val spki = SslErrorPolicy.extractSpkiSha256Hex(FakeX509Certificate(generateRsaPublicKey()))!!
        val nowMs = 1_700_000_000_000L

        for (i in 0 until InMemorySslOverrideRepository.MAX_STORED_OVERRIDES) {
            repo.grantOverride(
                host = "long-$i.example.com",
                spkiSha256Hex = spki,
                ttlSeconds = SslErrorPolicy.MAX_TTL_SECONDS,
                nowMs = nowMs,
            )
        }

        repo.grantOverride(
            host = "short-new.example.com",
            spkiSha256Hex = spki,
            ttlSeconds = 60L,
            nowMs = nowMs,
        )

        assertTrue(
            "Expected newly granted shorter-TTL override to be retained",
            repo.isAllowed("short-new.example.com", spki, nowMs + 1_000L),
        )

        val retainedLongCount = (0 until InMemorySslOverrideRepository.MAX_STORED_OVERRIDES).count { i ->
            repo.isAllowed("long-$i.example.com", spki, nowMs + 1_000L)
        }
        assertEquals(InMemorySslOverrideRepository.MAX_STORED_OVERRIDES - 1, retainedLongCount)
    }

    @Test
    fun runSslIoStep_failureAndCancellation_dispatchesCancelOntoMainDispatcher() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "ssl-io-test") }
        val mainExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "ssl-main-test") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        try {
            val expectedMainThread = kotlinx.coroutines.withContext(mainDispatcher) { Thread.currentThread() }

            // 1. IO failure switches to mainDispatcher before invoking onCancel
            val cancelThreadOnFailure = AtomicReference<Thread?>(null)
            var mainResultCalled = false
            launch(ioDispatcher) {
                CoreWebViewClient.runSslIoStep(
                    mainDispatcher = mainDispatcher,
                    isDestroyed = { false },
                    onCancel = { cancelThreadOnFailure.set(Thread.currentThread()) },
                    ioWork = { throw IOException("db read error") },
                    onMainResult = { mainResultCalled = true },
                )
            }.join()
            assertSame(expectedMainThread, cancelThreadOnFailure.get())
            assertFalse(mainResultCalled)

            // 2. Coroutine cancellation still switches to NonCancellable + mainDispatcher for onCancel
            val ioEntered = CompletableDeferred<Unit>()
            val cancelThreadOnCancel = AtomicReference<Thread?>(null)
            val cancelledJob = launch(ioDispatcher) {
                CoreWebViewClient.runSslIoStep(
                    mainDispatcher = mainDispatcher,
                    isDestroyed = { false },
                    onCancel = { cancelThreadOnCancel.set(Thread.currentThread()) },
                    ioWork = {
                        ioEntered.complete(Unit)
                        CompletableDeferred<Boolean>().await()
                    },
                    onMainResult = { mainResultCalled = true },
                )
            }
            ioEntered.await()
            cancelledJob.cancel(CancellationException("webview closing"))
            cancelledJob.join()
            assertSame(expectedMainThread, cancelThreadOnCancel.get())
            assertFalse(mainResultCalled)

            // 3. Successful IO runs onMainResult on mainDispatcher when not destroyed
            val resultThreadOnSuccess = AtomicReference<Thread?>(null)
            var cancelledOnSuccess = false
            launch(ioDispatcher) {
                CoreWebViewClient.runSslIoStep(
                    mainDispatcher = mainDispatcher,
                    isDestroyed = { false },
                    onCancel = { cancelledOnSuccess = true },
                    ioWork = { true },
                    onMainResult = { allowed ->
                        if (allowed) {
                            resultThreadOnSuccess.set(Thread.currentThread())
                        }
                    },
                )
            }.join()
            assertSame(expectedMainThread, resultThreadOnSuccess.get())
            assertFalse(cancelledOnSuccess)
        } finally {
            ioDispatcher.close()
            mainDispatcher.close()
        }
    }

    private fun generateRsaPublicKey(): PublicKey {
        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(2048)
        return generator.generateKeyPair().public
    }

    private class FakeX509Certificate(
        private val pubKey: PublicKey,
        private val subjectCn: String = "test.example.com",
        private val issuerCn: String = "Test Issuer",
        private val validFrom: Date = Date(1_700_000_000_000L),
        private val validUntil: Date = Date(1_800_000_000_000L),
    ) : X509Certificate() {
        override fun getPublicKey(): PublicKey = pubKey
        override fun getSubjectX500Principal(): X500Principal = X500Principal("CN=$subjectCn")
        override fun getIssuerX500Principal(): X500Principal = X500Principal("CN=$issuerCn")
        override fun getNotBefore(): Date = validFrom
        override fun getNotAfter(): Date = validUntil

        override fun getEncoded(): ByteArray = pubKey.encoded
        override fun verify(key: PublicKey?) = Unit
        override fun verify(key: PublicKey?, sigProvider: String?) = Unit
        override fun toString(): String = "FakeX509Certificate(CN=$subjectCn)"
        override fun checkValidity() = Unit
        override fun checkValidity(date: Date?) = Unit
        override fun getVersion(): Int = 3
        override fun getSerialNumber(): BigInteger = BigInteger.ONE
        override fun getIssuerDN(): Principal = issuerX500Principal
        override fun getSubjectDN(): Principal = subjectX500Principal
        override fun getTBSCertificate(): ByteArray = ByteArray(0)
        override fun getSignature(): ByteArray = ByteArray(0)
        override fun getSigAlgName(): String = "SHA256withRSA"
        override fun getSigAlgOID(): String = "1.2.840.113549.1.1.11"
        override fun getSigAlgParams(): ByteArray? = null
        override fun getIssuerUniqueID(): BooleanArray? = null
        override fun getSubjectUniqueID(): BooleanArray? = null
        override fun getKeyUsage(): BooleanArray? = null
        override fun getBasicConstraints(): Int = -1
        override fun hasUnsupportedCriticalExtension(): Boolean = false
        override fun getCriticalExtensionOIDs(): MutableSet<String>? = null
        override fun getNonCriticalExtensionOIDs(): MutableSet<String>? = null
        override fun getExtensionValue(oid: String?): ByteArray? = null
    }
}
