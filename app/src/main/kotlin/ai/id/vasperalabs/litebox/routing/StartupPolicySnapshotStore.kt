package ai.id.vasperalabs.litebox.routing

import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxPolicy
import ai.id.vasperalabs.litebox.core.model.SandboxPolicyValidator
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

/** Compact on-disk JSON mirror of `litebox.db` startup policies, custom profiles, and Lite-App sandbox assignments. */
@Serializable
data class StartupPolicySnapshot(
    @SerialName("schema_version")
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val policies: Map<String, SandboxPolicy> = emptyMap(),
    @SerialName("custom_profiles")
    val customProfiles: Map<String, CustomSandboxProfile> = emptyMap(),
    @SerialName("lite_app_sandboxes")
    val liteAppSandboxes: Map<String, String> = emptyMap(),
) {
    /** Returns the normalized policy for [sandboxId], falling back to defaults when absent. */
    fun policyFor(sandboxId: SandboxId): SandboxPolicy =
        policies[sandboxId.storageKey]?.let { stored ->
            if (stored.sandboxId == sandboxId) {
                SandboxPolicyValidator.normalizePolicy(stored)
            } else {
                null
            }
        } ?: SandboxPolicyValidator.normalizePolicy(SandboxPolicy(sandboxId = sandboxId))

    /** Returns `true` when [sandbox] is Incognito or explicitly marked ephemeral in the snapshot. */
    fun isEphemeral(sandbox: Sandbox): Boolean {
        if (sandbox == Sandbox.INCOGNITO) return true
        return policies[SandboxId.BuiltIn(sandbox).storageKey]?.ephemeral == true
    }

    /** Returns the [CustomSandboxProfile] matching [sandboxId] if present. */
    fun customProfileFor(sandboxId: SandboxId): CustomSandboxProfile? {
        val customId = sandboxId as? SandboxId.CustomProfile ?: return null
        return customProfiles[customId.profileId]
    }

    /** Returns the stored sandbox key for [key], or `null` when absent. */
    fun sandboxForLiteApp(key: String): String? = liteAppSandboxes[key]

    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
    }
}

/** Symlink-safe atomic reader/writer for [StartupPolicySnapshot] inside `filesDir`. */
object StartupPolicySnapshotStore {
    internal const val SNAPSHOT_FILENAME: String = "startup_policy_snapshot.json"
    private const val TEMP_PREFIX: String = ".startup_policy_snapshot."
    private const val TEMP_SUFFIX: String = ".tmp"
    private const val MAX_SNAPSHOT_BYTES: Long = 2L * 1024L * 1024L

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** Returns the canonical target [File] for the startup snapshot inside [filesDir]. */
    fun snapshotFile(filesDir: File): File = File(filesDir, SNAPSHOT_FILENAME)

    /** Reads and validates [StartupPolicySnapshot] from [filesDir], returning `null` if absent, symlinked, or invalid. */
    fun readOrNull(filesDir: File): StartupPolicySnapshot? = runCatching {
        if (Files.isSymbolicLink(filesDir.toPath()) || !filesDir.isDirectory) {
            return null
        }
        val canonicalDir = filesDir.canonicalFile
        val rawFile = File(canonicalDir, SNAPSHOT_FILENAME)
        val rawPath = rawFile.toPath()
        if (!Files.exists(rawPath, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(rawPath)) {
            return null
        }
        val canonicalFile = rawFile.canonicalFile
        if (canonicalFile.parentFile != canonicalDir || !canonicalFile.isFile) {
            return null
        }
        val length = canonicalFile.length()
        if (length !in 1L..MAX_SNAPSHOT_BYTES) {
            return null
        }
        val rawText = canonicalFile.readText(Charsets.UTF_8)
        if (rawText.isBlank()) {
            return null
        }
        val decoded = json.decodeFromString(StartupPolicySnapshot.serializer(), rawText)
        if (decoded.schemaVersion != StartupPolicySnapshot.CURRENT_SCHEMA_VERSION) {
            return null
        }
        decoded
    }.getOrNull()

    /** Atomically writes [snapshot] into [filesDir] via a sibling temp file, rejecting symlink escapes. */
    fun writeAtomically(filesDir: File, snapshot: StartupPolicySnapshot) {
        if (Files.isSymbolicLink(filesDir.toPath())) {
            return
        }
        if (!filesDir.exists()) {
            filesDir.mkdirs()
        }
        if (!filesDir.isDirectory) {
            return
        }
        val canonicalDir = filesDir.canonicalFile
        val targetFile = File(canonicalDir, SNAPSHOT_FILENAME)
        if (Files.isSymbolicLink(targetFile.toPath())) {
            Files.deleteIfExists(targetFile.toPath())
        }
        val encoded = json.encodeToString(StartupPolicySnapshot.serializer(), snapshot)
        val tempFile = File.createTempFile(TEMP_PREFIX, TEMP_SUFFIX, canonicalDir)
        try {
            tempFile.writeText(encoded, Charsets.UTF_8)
            try {
                Files.move(
                    tempFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tempFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        } finally {
            try {
                Files.deleteIfExists(tempFile.toPath())
            } catch (_: Throwable) {
            }
        }
    }
}
