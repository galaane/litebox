package ai.id.vasperalabs.litebox.core.prefs

import ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository
import ai.id.vasperalabs.litebox.core.database.SandboxActivityRepository
import ai.id.vasperalabs.litebox.core.database.SslOverrideRepositoryStore
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.database.prefs.PrefsDatabase
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRule
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SslOverride
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Lossless, idempotent one-time migrator moving Track 2/3 runtime state (`domain_ua_rules_v1`,
 * `ssl_overrides_v1`, `sandbox_last_active_ms_v1`) from `prefs.db` JSON blobs into indexed
 * `litebox.db` v2 tables.
 *
 * Step 1 commits all rows inside one `litebox.db` transaction using `INSERT OR IGNORE` / monotonic
 * `max(existing, legacy)` so newer v2 edits are never overwritten on retry. Step 2 clears the
 * legacy keys and sets `storage_v2_migration_done = 1` in `prefs.db` ONLY after Step 1 commits.
 */
class StorageV2Migrator(
    private val prefsDatabase: PrefsDatabase,
    private val liteBoxDatabase: LiteBoxDatabase,
    private val domainUserAgentRuleRepository: DomainUserAgentRuleRepository,
    private val sslOverrideRepositoryStore: SslOverrideRepositoryStore,
    private val sandboxActivityRepository: SandboxActivityRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val lockFile: File? = null,
    private val crossProcessLock: ((() -> Boolean) -> Boolean)? = null,
) {
    private val prefQueries get() = prefsDatabase.prefQueries
    private val mutex = Mutex()
    private val lock = ReentrantLock()

    @Volatile
    private var completedFastPath: Boolean = false

    private val json = Json {
        prettyPrint = false
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val rulesSerializer = ListSerializer(DomainUserAgentRule.serializer())
    private val sslSerializer = ListSerializer(SslOverride.serializer())
    private val activitySerializer = MapSerializer(String.serializer(), Long.serializer())

    /**
     * Runs the v1 -> v2 migration if not yet completed, returning `true` if migration executed or
     * `false` if already completed previously.
     */
    suspend fun migrateIfNeeded(): Boolean {
        if (completedFastPath) return false
        return mutex.withLock {
            if (completedFastPath) return@withLock false
            withContext(ioDispatcher) {
                lock.withLock {
                    migrateIfNeededSync()
                }
            }
        }
    }

    /**
     * Synchronously ensures v1 -> v2 migration has completed before first v2 read in any process
     * that starts before `:main`'s startup upgrade coordinator finishes.
     */
    fun ensureMigratedBlocking() {
        if (completedFastPath) return
        lock.withLock {
            migrateIfNeededSync()
        }
    }

    private fun migrateIfNeededSync(): Boolean {
        if (completedFastPath) return false
        return withCrossProcessLock {
            if (completedFastPath) return@withCrossProcessLock false
            val doneFlag = prefQueries.getByKey(PrefsKeys.STORAGE_V2_MIGRATION_DONE)
                .executeAsOneOrNull()
                ?.value_
            if (doneFlag == "1") {
                completedFastPath = true
                return@withCrossProcessLock false
            }

            val legacyUaRules = decodeLegacyJson(
                raw = prefQueries.getByKey(PrefsKeys.DOMAIN_UA_RULES_V1).executeAsOneOrNull()?.value_,
                serializer = rulesSerializer,
                default = emptyList(),
            )
            val legacySslOverrides = decodeLegacyJson(
                raw = prefQueries.getByKey(PrefsKeys.SSL_OVERRIDES_V1).executeAsOneOrNull()?.value_,
                serializer = sslSerializer,
                default = emptyList(),
            )
            val legacyActivityMap = decodeLegacyJson(
                raw = prefQueries.getByKey(PrefsKeys.SANDBOX_LAST_ACTIVE_MS_V1).executeAsOneOrNull()?.value_,
                serializer = activitySerializer,
                default = emptyMap(),
            )

            val nowMs = clockMs()
            liteBoxDatabase.transaction {
                domainUserAgentRuleRepository.mergeLegacyRulesIfAbsentLocked(legacyUaRules, nowMs = nowMs)
                sslOverrideRepositoryStore.mergeLegacyOverridesIfAbsentLocked(legacySslOverrides, nowMs = nowMs)
                for ((suffix, timestampMs) in legacyActivityMap) {
                    val parsedId = SandboxId.parse(suffix.trim()) ?: continue
                    if (parsedId == SandboxId.BuiltIn(Sandbox.DEFAULT) ||
                        parsedId == SandboxId.BuiltIn(Sandbox.INCOGNITO)
                    ) {
                        continue
                    }
                    sandboxActivityRepository.recordActiveMonotonicLocked(parsedId, timestampMs)
                }
            }

            // Clear legacy keys and mark done ONLY after litebox.db transaction commits.
            prefsDatabase.transaction {
                prefQueries.deleteByKey(PrefsKeys.DOMAIN_UA_RULES_V1)
                prefQueries.deleteByKey(PrefsKeys.SSL_OVERRIDES_V1)
                prefQueries.deleteByKey(PrefsKeys.SANDBOX_LAST_ACTIVE_MS_V1)
                prefQueries.upsert(PrefsKeys.STORAGE_V2_MIGRATION_DONE, "1")
            }

            completedFastPath = true
            true
        }
    }

    private fun withCrossProcessLock(block: () -> Boolean): Boolean {
        val customLock = crossProcessLock
        if (customLock != null) {
            return customLock(block)
        }
        val file = lockFile ?: return block()
        val lockKey = try {
            file.canonicalPath
        } catch (_: IOException) {
            file.absolutePath
        }
        val inProcessFileLock = processMigrationLocks.computeIfAbsent(lockKey) { ReentrantLock() }
        return inProcessFileLock.withLock {
            file.parentFile?.mkdirs()
            RandomAccessFile(file, "rw").use { raf ->
                raf.channel.use { channel ->
                    channel.lock().use {
                        block()
                    }
                }
            }
        }
    }

    private fun <T> decodeLegacyJson(raw: String?, serializer: KSerializer<T>, default: T): T {
        if (raw.isNullOrBlank()) return default
        return try {
            json.decodeFromString(serializer, raw)
        } catch (_: SerializationException) {
            default
        } catch (_: IllegalArgumentException) {
            default
        }
    }

    private companion object {
        private val processMigrationLocks = ConcurrentHashMap<String, ReentrantLock>()
    }
}
