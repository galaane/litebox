package ai.id.vasperalabs.litebox.core.domain.sandbox

import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxDomainRule
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxMetadata
import ai.id.vasperalabs.litebox.core.model.SandboxPolicy
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Resolved sandbox selection binding raw DB column to built-in/custom UI metadata. */
data class ResolvedSandboxSelection(
    val sandboxId: SandboxId,
    val sandbox: Sandbox,
    val customProfile: CustomSandboxProfile?,
    val displayLabel: String?,
)

/** Unified snapshot of built-in sandbox metadata, custom container profiles, and capability state. */
data class SandboxUiSnapshot(
    val metadata: List<SandboxMetadata> = emptyList(),
    val labelsBySandbox: Map<Sandbox, String> = emptyMap(),
    val disabledSandboxes: Set<Sandbox> = emptySet(),
    val customProfiles: List<CustomSandboxProfile> = emptyList(),
    val customProfilesById: Map<String, CustomSandboxProfile> = emptyMap(),
    val supportsMultiProfile: Boolean = true,
) {
    /** Resolves a persisted [rawSandbox] string against built-in labels and [customProfilesById]. */
    fun resolveSelection(rawSandbox: String?): ResolvedSandboxSelection {
        val sandboxId = SandboxId.parseOrDefault(rawSandbox)
        val sandbox = (sandboxId as? SandboxId.BuiltIn)?.sandbox ?: Sandbox.DEFAULT
        val customProfile = (sandboxId as? SandboxId.CustomProfile)?.let { customProfilesById[it.profileId] }
        val displayLabel = when (sandboxId) {
            is SandboxId.BuiltIn -> labelsBySandbox[sandboxId.sandbox]
            is SandboxId.CustomProfile -> customProfile?.displayName
        }
        return ResolvedSandboxSelection(
            sandboxId = sandboxId,
            sandbox = sandbox,
            customProfile = customProfile,
            displayLabel = displayLabel,
        )
    }

    /** Builds a `storageKey -> displayName` map covering all built-in sandboxes and custom profiles. */
    fun buildDisplayNamesByStorageKey(): Map<String, String> {
        val result = HashMap<String, String>(Sandbox.entries.size + customProfiles.size)
        val metadataBySandbox = metadata.associateBy { it.sandbox }
        for (sandbox in Sandbox.entries) {
            val custom = metadataBySandbox[sandbox]?.label?.trim()?.takeIf { it.isNotEmpty() }
            val fallback = sandbox.colorName ?: when (sandbox) {
                Sandbox.INCOGNITO -> "Incognito"
                else -> "Default"
            }
            result[sandbox.suffix] = custom ?: fallback
        }
        for (profile in customProfiles) {
            result[profile.profileId] = profile.displayName
        }
        return result
    }
}

/** Direct snapshot of persisted sandbox governance policies and domain containment rules. */
data class SandboxPolicyGovernanceSnapshot(
    val policies: List<SandboxPolicy> = emptyList(),
    val domainRules: List<SandboxDomainRule> = emptyList(),
)

/**
 * Shared loader for sandbox metadata, labels, disabled sets, custom WebView Multi-Profile containers,
 * and governance policies/rules using direct one-shot queries instead of Flow registrations.
 */
class SandboxUiSnapshotLoader(
    private val liteAppRepository: LiteAppRepository,
    private val sandboxPolicyRepository: SandboxPolicyRepository? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Loads built-in sandbox metadata + custom profiles + Multi-Profile support flag on [ioDispatcher]. */
    suspend fun loadUiSnapshot(
        supportsMultiProfileProvider: () -> Boolean = { true },
        excludeNonRenameableLabels: Boolean = false,
        ignoreCustomProfileErrors: Boolean = true,
    ): SandboxUiSnapshot = withContext(ioDispatcher) {
        val metadata = liteAppRepository.getSandboxMetadata()
        val labels = metadata
            .mapNotNull { meta ->
                if (excludeNonRenameableLabels && meta.sandbox.colorName == null) {
                    return@mapNotNull null
                }
                val label = meta.label?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                meta.sandbox to label
            }
            .toMap()
        val disabled = metadata
            .filter { it.sandbox.colorName != null && !it.enabled }
            .mapTo(HashSet()) { it.sandbox }
        val customProfiles = if (sandboxPolicyRepository != null) {
            if (ignoreCustomProfileErrors) {
                runCancellableCatching { sandboxPolicyRepository.getCustomProfiles() }.getOrDefault(emptyList())
            } else {
                sandboxPolicyRepository.getCustomProfiles()
            }
        } else {
            emptyList()
        }
        val customProfilesById = customProfiles.associateBy { it.profileId }
        val supportsMultiProfile = runCatching { supportsMultiProfileProvider() }.getOrDefault(true)
        SandboxUiSnapshot(
            metadata = metadata,
            labelsBySandbox = labels,
            disabledSandboxes = disabled,
            customProfiles = customProfiles,
            customProfilesById = customProfilesById,
            supportsMultiProfile = supportsMultiProfile,
        )
    }

    /** Loads all sandbox policies and domain containment rules via direct SQLite queries. */
    suspend fun loadGovernanceSnapshot(): SandboxPolicyGovernanceSnapshot = withContext(ioDispatcher) {
        val repo = sandboxPolicyRepository ?: return@withContext SandboxPolicyGovernanceSnapshot()
        val policies = runCancellableCatching { repo.getAllPolicies() }.getOrDefault(emptyList())
        val domainRules = runCancellableCatching { repo.getAllDomainRules() }.getOrDefault(emptyList())
        SandboxPolicyGovernanceSnapshot(
            policies = policies,
            domainRules = domainRules,
        )
    }
}
