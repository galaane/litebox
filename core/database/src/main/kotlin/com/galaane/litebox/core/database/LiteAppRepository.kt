package com.galaane.litebox.core.database

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.db.SqlDriver
import com.galaane.litebox.core.database.litebox.Endpoint as DbEndpoint
import com.galaane.litebox.core.database.litebox.Folder as DbFolder
import com.galaane.litebox.core.database.litebox.LiteApp as DbLiteApp
import com.galaane.litebox.core.database.litebox.LiteAppFolder as DbLiteAppFolder
import com.galaane.litebox.core.database.litebox.LiteAppSubset
import com.galaane.litebox.core.database.litebox.LiteBoxDatabase
import com.galaane.litebox.core.database.litebox.SandboxMetadata as DbSandboxMetadata
import com.galaane.litebox.core.database.litebox.Tag as DbTag
import com.galaane.litebox.core.model.CoreWebViewSettings
import com.galaane.litebox.core.model.CustomSandboxProfile
import com.galaane.litebox.core.model.DEFAULT_LITE_APP_KEY
import com.galaane.litebox.core.model.DomainUserAgentRuleValidator
import com.galaane.litebox.core.model.Endpoint
import com.galaane.litebox.core.model.EndpointRole
import com.galaane.litebox.core.model.Folder
import com.galaane.litebox.core.model.LiteApp
import com.galaane.litebox.core.model.LiteAppFolderMembership
import com.galaane.litebox.core.model.LiteAppSummary
import com.galaane.litebox.core.model.LiteAppValidators
import com.galaane.litebox.core.model.PendingUrlAction
import com.galaane.litebox.core.model.Permissions
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxDomainRule
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.SandboxMetadata
import com.galaane.litebox.core.model.SandboxPolicy
import com.galaane.litebox.core.model.SandboxPolicyValidator
import com.galaane.litebox.core.model.SandboxProfileValidator
import com.galaane.litebox.core.model.Tag
import com.galaane.litebox.core.model.UserScriptRef
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Root Home entry identity used when atomically reordering mixed Lite-Apps and folders. */
sealed interface HomeOrderEntry {
    /** A loose Lite-App entry identified by storage [key]. */
    data class LiteApp(val key: String) : HomeOrderEntry

    /** A Home folder entry identified by database [folderId]. */
    data class Folder(val folderId: Long) : HomeOrderEntry
}

/** Portable export snapshot of a persisted Lite-App and its attached endpoints, tags, folder, and UserScripts. */
data class LiteAppExportBundle(
    val liteApp: LiteApp,
    val endpoints: List<Endpoint>,
    val tagNames: List<String>,
    val userScripts: List<UserScriptRef>,
    val sandboxMetadata: SandboxMetadata? = null,
    val customSandboxProfile: CustomSandboxProfile? = null,
    val sandboxPolicy: SandboxPolicy? = null,
    val sandboxDomainRules: List<SandboxDomainRule> = emptyList(),
    val folderName: String? = null,
)

/** Import/restore snapshot used to create or overwrite a persisted Lite-App and its attached child rows. */
data class LiteAppRestoreBundle(
    val liteApp: LiteApp,
    val endpoints: List<Endpoint>,
    val tagNames: List<String>,
    val userScripts: List<UserScriptRef>,
    val sandboxMetadata: SandboxMetadata? = null,
    val customSandboxProfile: CustomSandboxProfile? = null,
    val sandboxPolicy: SandboxPolicy? = null,
    val sandboxDomainRules: List<SandboxDomainRule> = emptyList(),
    val folderName: String? = null,
)

/** Sole repository owning `LiteApp`, `Endpoint`, `Tag`, `UserScript`, `PendingUrl`, and `SandboxMetadata` persistence in `litebox.db`. */
class LiteAppRepository(
    private val database: LiteBoxDatabase,
    private val driver: SqlDriver,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onSandboxAssignmentMutated: () -> Unit = {},
) {
    private val liteAppQueries get() = database.liteAppQueries
    private val pendingUrlQueries get() = database.pendingUrlQueries
    private val sandboxMetadataQueries get() = database.sandboxMetadataQueries
    private val sandboxPoliciesQueries get() = database.sandboxPoliciesQueries

    /** Emits ordered home Lite-App summaries excluding the reserved `DEFAULT` row. */
    fun observeHomeLiteApps(): Flow<List<LiteAppSummary>> =
        liteAppQueries.liteAppsForHome()
            .asFlow()
            .mapToList(ioDispatcher)
            .map { rows -> rows.map { it.toSummary() } }

    /** Returns ordered home Lite-App summaries excluding the reserved `DEFAULT` row. */
    suspend fun getLiteAppsForHome(): List<LiteAppSummary> = withContext(ioDispatcher) {
        liteAppQueries.liteAppsForHome().executeAsList().map { it.toSummary() }
    }

    /** Returns the number of saved non-`DEFAULT` Lite-Apps. */
    suspend fun countLiteApps(): Int = withContext(ioDispatcher) {
        liteAppQueries.countLiteApps().executeAsOne().toInt()
    }

    /** Emits all persisted [LiteApp] records excluding the reserved `DEFAULT` row. */
    fun observeAllLiteApps(): Flow<List<LiteApp>> =
        liteAppQueries.getAllLiteApps()
            .asFlow()
            .mapToList(ioDispatcher)
            .map { rows -> rows.map { it.toDomain() } }

    /** Returns the full [LiteApp] matching [key], or `null` if absent. */
    suspend fun getByKey(key: String): LiteApp? = withContext(ioDispatcher) {
        liteAppQueries.findLiteAppByKey(key).executeAsOneOrNull()?.toDomain()
    }

    /** Returns the first [LiteApp] whose `startUrl` matches [startUrl], or `null` if absent. */
    suspend fun getByStartUrl(startUrl: String): LiteApp? = withContext(ioDispatcher) {
        liteAppQueries.findLiteAppByStartUrl(startUrl).executeAsList().firstOrNull()?.toDomain()
    }

    /** Returns all persisted Lite-Apps excluding the reserved `DEFAULT` row. */
    suspend fun getAllLiteApps(): List<LiteApp> = withContext(ioDispatcher) {
        liteAppQueries.getAllLiteApps().executeAsList().map { it.toDomain() }
    }

    /** Returns Lite-App summaries assigned to [sandbox], treating `NULL`/`""` as [Sandbox.DEFAULT]. */
    suspend fun getLiteAppsInSandbox(sandbox: Sandbox): List<LiteAppSummary> = withContext(ioDispatcher) {
        liteAppQueries.getLiteAppsInSandbox(sandbox.suffix).executeAsList().map { it.toSummary() }
    }

    /** Returns WebView settings for [key], falling back to default [CoreWebViewSettings] when unset. */
    suspend fun getSettings(key: String = DEFAULT_LITE_APP_KEY): CoreWebViewSettings = withContext(ioDispatcher) {
        liteAppQueries.getSettings(key).executeAsOneOrNull()?.settings ?: CoreWebViewSettings()
    }

    /** Returns runtime permissions for [key], falling back to default [Permissions] when unset. */
    suspend fun getPermissions(key: String = DEFAULT_LITE_APP_KEY): Permissions = withContext(ioDispatcher) {
        liteAppQueries.getPermissions(key).executeAsOneOrNull()?.permissions ?: Permissions()
    }

    /** Inserts or updates [liteApp] using `ON CONFLICT(key) DO UPDATE` so FK child rows are preserved. */
    suspend fun upsertLiteApp(liteApp: LiteApp) {
        withContext(ioDispatcher) {
            liteAppQueries.upsertLiteApp(
                key = liteApp.key,
                name = liteApp.name,
                startUrl = liteApp.startUrl,
                sandbox = liteApp.sandbox,
                themeColorHex = liteApp.themeColorHex,
                displayOrder = liteApp.displayOrder,
                priority = liteApp.priority,
                settings = liteApp.settings,
                permissions = liteApp.permissions,
            )
            onSandboxAssignmentMutated()
        }
    }

    /** Updates the home display sort position of Lite-App [key]. */
    suspend fun updateDisplayOrder(key: String, displayOrder: Long?) {
        withContext(ioDispatcher) {
            liteAppQueries.updateDisplayOrder(displayOrder = displayOrder, key = key)
        }
    }

    /** Persists contiguous `0..N-1` home display positions for [orderedKeys] inside one transaction. */
    suspend fun reorderLiteApps(orderedKeys: List<String>) {
        withContext(ioDispatcher) {
            if (orderedKeys.isEmpty()) return@withContext
            database.transaction {
                orderedKeys.forEachIndexed { index, key ->
                    liteAppQueries.updateDisplayOrder(displayOrder = index.toLong(), key = key)
                }
            }
        }
    }

    /** Assigns Lite-App [key] to isolation profile [sandbox]. */
    suspend fun updateSandbox(key: String, sandbox: Sandbox) {
        withContext(ioDispatcher) {
            liteAppQueries.updateSandbox(sandbox = sandbox.suffix, key = key)
            onSandboxAssignmentMutated()
        }
    }

    /** Assigns Lite-App [key] to isolation container [sandboxId]. */
    suspend fun updateSandbox(key: String, sandboxId: SandboxId) {
        withContext(ioDispatcher) {
            liteAppQueries.updateSandbox(sandbox = sandboxId.storageKey, key = key)
            onSandboxAssignmentMutated()
        }
    }

    /** Persists [settings] for [key], creating the reserved `DEFAULT` row if absent. */
    suspend fun updateSettings(key: String, settings: CoreWebViewSettings) {
        withContext(ioDispatcher) {
            database.transaction {
                if (key == DEFAULT_LITE_APP_KEY && liteAppQueries.findLiteAppByKey(key).executeAsOneOrNull() == null) {
                    liteAppQueries.upsertLiteApp(
                        key = DEFAULT_LITE_APP_KEY,
                        name = DEFAULT_LITE_APP_KEY,
                        startUrl = "",
                        sandbox = null,
                        themeColorHex = null,
                        displayOrder = null,
                        priority = null,
                        settings = settings,
                        permissions = Permissions(),
                    )
                } else {
                    liteAppQueries.updateSettings(settings = settings, key = key)
                }
            }
        }
    }

    /**
     * Replaces matching [oldUserAgent] with [newUserAgent] across all persisted Lite-Apps and `DEFAULT`
     * inside one transaction, preserving `desktopMode` and all other WebView settings.
     */
    suspend fun replaceUserAgentAcrossLiteApps(oldUserAgent: String, newUserAgent: String): Int {
        if (oldUserAgent.isBlank()) return 0
        val sanitizedNew = DomainUserAgentRuleValidator
            .sanitizeAndValidateUserAgent(newUserAgent)
            .getOrThrow()
        if (oldUserAgent == sanitizedNew) return 0
        return withContext(ioDispatcher) {
            database.transactionWithResult {
                replaceUserAgentInTransaction(
                    database = database,
                    oldUserAgent = oldUserAgent,
                    sanitizedNewUserAgent = sanitizedNew,
                )
            }
        }
    }

    /**
     * Resets every persisted Lite-App and `DEFAULT` currently using [deletedUserAgent] back to
     * mobile defaults via [CoreWebViewSettings.withSelectedUserAgent].
     */
    suspend fun resetDeletedUserAgentAcrossLiteApps(deletedUserAgent: String): Int {
        if (deletedUserAgent.isBlank()) return 0
        return withContext(ioDispatcher) {
            database.transactionWithResult {
                resetDeletedUserAgentInTransaction(
                    database = database,
                    deletedUserAgent = deletedUserAgent,
                )
            }
        }
    }

    /** Counts persisted Lite-Apps (including `DEFAULT` when present) whose active setting equals [userAgent]. */
    suspend fun countLiteAppsUsingUserAgent(userAgent: String): Int {
        if (userAgent.isBlank()) return 0
        return withContext(ioDispatcher) {
            database.transactionWithResult {
                allAppsIncludingDefaultLocked(database).count { row ->
                    (row.settings ?: CoreWebViewSettings()).userAgent == userAgent
                }
            }
        }
    }

    internal companion object {
        internal fun replaceUserAgentInTransaction(
            database: LiteBoxDatabase,
            oldUserAgent: String,
            sanitizedNewUserAgent: String,
        ): Int {
            if (oldUserAgent.isBlank() || oldUserAgent == sanitizedNewUserAgent) return 0
            return updateMatchingUserAgentLocked(database, oldUserAgent) { settings ->
                settings.copy(userAgent = sanitizedNewUserAgent)
            }
        }

        internal fun resetDeletedUserAgentInTransaction(
            database: LiteBoxDatabase,
            deletedUserAgent: String,
        ): Int {
            if (deletedUserAgent.isBlank()) return 0
            return updateMatchingUserAgentLocked(database, deletedUserAgent) { settings ->
                settings.withSelectedUserAgent(CoreWebViewSettings.USER_AGENT_MOBILE)
            }
        }

        private fun allAppsIncludingDefaultLocked(database: LiteBoxDatabase): List<DbLiteApp> {
            val queries = database.liteAppQueries
            val apps = queries.getAllLiteApps().executeAsList()
            val defaultApp = queries.findLiteAppByKey(DEFAULT_LITE_APP_KEY).executeAsOneOrNull()
            return if (defaultApp != null) apps + defaultApp else apps
        }

        private fun updateMatchingUserAgentLocked(
            database: LiteBoxDatabase,
            targetUserAgent: String,
            transform: (CoreWebViewSettings) -> CoreWebViewSettings,
        ): Int {
            val queries = database.liteAppQueries
            var updatedCount = 0
            for (row in allAppsIncludingDefaultLocked(database)) {
                val currentSettings = row.settings ?: CoreWebViewSettings()
                if (currentSettings.userAgent == targetUserAgent) {
                    val updatedSettings = transform(currentSettings)
                    if (updatedSettings != currentSettings) {
                        queries.updateSettings(settings = updatedSettings, key = row.key)
                        updatedCount++
                    }
                }
            }
            return updatedCount
        }
    }

    /** Persists [permissions] for [key], creating the reserved `DEFAULT` row if absent. */
    suspend fun updatePermissions(key: String, permissions: Permissions) {
        withContext(ioDispatcher) {
            database.transaction {
                if (key == DEFAULT_LITE_APP_KEY && liteAppQueries.findLiteAppByKey(key).executeAsOneOrNull() == null) {
                    liteAppQueries.upsertLiteApp(
                        key = DEFAULT_LITE_APP_KEY,
                        name = DEFAULT_LITE_APP_KEY,
                        startUrl = "",
                        sandbox = null,
                        themeColorHex = null,
                        displayOrder = null,
                        priority = null,
                        settings = CoreWebViewSettings(),
                        permissions = permissions,
                    )
                } else {
                    liteAppQueries.updatePermissions(permissions = permissions, key = key)
                }
            }
        }
    }

    /** Deletes Lite-App [key], cascade-deleting child endpoints, tag links, and user scripts. */
    suspend fun deleteLiteAppByKey(key: String) {
        withContext(ioDispatcher) {
            liteAppQueries.deleteLiteAppByKey(key)
            onSandboxAssignmentMutated()
        }
    }

    /** Returns ordered endpoints of [role] attached to [liteAppKey]. */
    suspend fun getEndpoints(liteAppKey: String, role: EndpointRole): List<Endpoint> = withContext(ioDispatcher) {
        liteAppQueries.getEndpointsForLiteAppByRole(role = role, liteAppKey = liteAppKey)
            .executeAsList()
            .map { it.toDomain() }
    }

    /** Returns all endpoints attached to [liteAppKey] across all roles. */
    suspend fun getAllEndpoints(liteAppKey: String): List<Endpoint> = withContext(ioDispatcher) {
        liteAppQueries.getAllEndpointsForLiteApp(liteAppKey = liteAppKey)
            .executeAsList()
            .map { it.toDomain() }
    }

    /** Returns the total number of persisted endpoints across all saved non-`DEFAULT` Lite-Apps. */
    suspend fun countAllEndpoints(): Int = withContext(ioDispatcher) {
        liteAppQueries.countAllEndpoints().executeAsOne().toInt()
    }

    /** Inserts [endpoint], ignoring duplicate `(liteAppKey, role, url)` tuples. */
    suspend fun insertEndpoint(endpoint: Endpoint) {
        withContext(ioDispatcher) {
            liteAppQueries.insertEndpoint(
                liteAppKey = endpoint.liteAppKey,
                role = endpoint.role,
                url = endpoint.url,
                enabled = if (endpoint.enabled) 1L else 0L,
                name = endpoint.name,
                selector = endpoint.selector,
                displayOrder = endpoint.displayOrder,
            )
        }
    }

    /** Updates an existing [endpoint] row matched by [Endpoint.id]. */
    suspend fun updateEndpoint(endpoint: Endpoint) {
        withContext(ioDispatcher) {
            liteAppQueries.updateEndpoint(
                liteAppKey = endpoint.liteAppKey,
                role = endpoint.role,
                url = endpoint.url,
                enabled = if (endpoint.enabled) 1L else 0L,
                name = endpoint.name,
                selector = endpoint.selector,
                displayOrder = endpoint.displayOrder,
                id = endpoint.id,
            )
        }
    }

    /** Toggles the enabled state of endpoint [id]. */
    suspend fun setEndpointEnabled(id: Long, enabled: Boolean) {
        withContext(ioDispatcher) {
            liteAppQueries.setEndpointEnabled(enabled = if (enabled) 1L else 0L, id = id)
        }
    }

    /** Deletes endpoint [id]. */
    suspend fun deleteEndpoint(id: Long) {
        withContext(ioDispatcher) {
            liteAppQueries.deleteEndpointById(id)
        }
    }

    /** Returns all defined tags sorted by `displayOrder` and `name`. */
    suspend fun getAllTags(): List<Tag> = withContext(ioDispatcher) {
        liteAppQueries.getAllTags().executeAsList().map { it.toDomain() }
    }

    /** Inserts a tag with [name] and optional [displayOrder], ignoring duplicate names. */
    suspend fun insertTag(name: String, displayOrder: Long? = null) {
        withContext(ioDispatcher) {
            liteAppQueries.insertTag(name = name, displayOrder = displayOrder)
        }
    }

    /** Updates the display [name] and [displayOrder] of tag [id]. */
    suspend fun updateTag(id: Long, name: String, displayOrder: Long?) {
        withContext(ioDispatcher) {
            liteAppQueries.updateTag(name = name, displayOrder = displayOrder, id = id)
        }
    }

    /** Persists contiguous `0..N-1` sort positions for [orderedTags] inside one transaction. */
    suspend fun reorderTags(orderedTags: List<Tag>) {
        withContext(ioDispatcher) {
            if (orderedTags.isEmpty()) return@withContext
            database.transaction {
                orderedTags.forEachIndexed { index, tag ->
                    liteAppQueries.updateTag(
                        name = tag.name,
                        displayOrder = index.toLong(),
                        id = tag.id,
                    )
                }
            }
        }
    }

    /** Returns ordered tag names assigned to Lite-App [liteAppKey]. */
    suspend fun getTagNamesForLiteApp(liteAppKey: String): List<String> = withContext(ioDispatcher) {
        liteAppQueries.getTagNamesForLiteApp(liteAppKey).executeAsList()
    }

    /** Returns ordered Lite-App keys assigned to tag [tagId]. */
    suspend fun getLiteAppKeysForTag(tagId: Long): List<String> = withContext(ioDispatcher) {
        liteAppQueries.getLiteAppKeysForTag(tagId).executeAsList()
    }

    /** Returns an atomic mapping of each non-`DEFAULT` Lite-App key to its assigned tag IDs. */
    suspend fun getTagIdsByLiteApp(): Map<String, Set<Long>> = withContext(ioDispatcher) {
        val result = linkedMapOf<String, MutableSet<Long>>()
        for (row in liteAppQueries.getAllLiteAppTags().executeAsList()) {
            result.getOrPut(row.liteAppKey) { linkedSetOf() }.add(row.tagId)
        }
        result.mapValues { (_, ids) -> ids.toSet() }
    }

    /** Associates tag [tagId] with Lite-App [liteAppKey], ignoring existing links. */
    suspend fun addTagToLiteApp(liteAppKey: String, tagId: Long) {
        withContext(ioDispatcher) {
            liteAppQueries.addTagToLiteApp(liteAppKey = liteAppKey, tagId = tagId)
        }
    }

    /** Removes the association between Lite-App [liteAppKey] and tag [tagId]. */
    suspend fun removeTagFromLiteApp(liteAppKey: String, tagId: Long) {
        withContext(ioDispatcher) {
            liteAppQueries.removeTagFromLiteApp(liteAppKey = liteAppKey, tagId = tagId)
        }
    }

    /** Deletes tag [tagId] and cascades removal of its `LiteAppTag` links. */
    suspend fun deleteTag(tagId: Long) {
        withContext(ioDispatcher) {
            liteAppQueries.deleteTagById(tagId)
        }
    }

    /** Returns all Home folders ordered by `displayOrder` and `name`. */
    suspend fun getAllFolders(): List<Folder> = withContext(ioDispatcher) {
        liteAppQueries.getAllFolders().executeAsList().map { it.toDomain() }
    }

    /** Returns all non-`DEFAULT` Lite-App folder membership rows. */
    suspend fun getAllFolderMemberships(): List<LiteAppFolderMembership> = withContext(ioDispatcher) {
        liteAppQueries.getAllLiteAppFolders().executeAsList().map { it.toDomain() }
    }

    /**
     * Atomically creates a folder named [name] at [displayOrder] and assigns any existing
     * non-`DEFAULT` Lite-Apps in [memberKeys]. Returns `null` if [name] is invalid or duplicates
     * an existing folder case-insensitively.
     */
    suspend fun createFolderWithMembers(
        name: String,
        displayOrder: Long,
        memberKeys: List<String> = emptyList(),
    ): Folder? = withContext(ioDispatcher) {
        val validName = (LiteAppValidators.validateFolderName(name) as? LiteAppValidators.FolderValidationResult.Valid)
            ?.normalized
            ?: return@withContext null
        database.transactionWithResult {
            val existingFolders = liteAppQueries.getAllFolders().executeAsList()
            if (existingFolders.any { it.name.trim().equals(validName, ignoreCase = true) }) {
                return@transactionWithResult null
            }
            liteAppQueries.insertFolder(name = validName, displayOrder = displayOrder)
            val folderId = liteAppQueries.lastInsertRowId().executeAsOne()
            val validExistingKeys = if (memberKeys.isEmpty()) {
                emptySet()
            } else {
                liteAppQueries.liteAppsForHome().executeAsList()
                    .map { it.key }
                    .toSet()
            }
            memberKeys.asSequence()
                .filter { it != DEFAULT_LITE_APP_KEY && it in validExistingKeys }
                .distinct()
                .forEachIndexed { index, key ->
                    liteAppQueries.upsertLiteAppFolder(
                        liteAppKey = key,
                        folderId = folderId,
                        displayOrder = index.toLong(),
                    )
                }
            Folder(id = folderId, name = validName, displayOrder = displayOrder)
        }
    }

    /**
     * Renames folder [folderId] to [newName]. Returns `false` if invalid, absent, or if another
     * folder already uses that name case-insensitively.
     */
    suspend fun renameFolder(folderId: Long, newName: String): Boolean = withContext(ioDispatcher) {
        val validName = (LiteAppValidators.validateFolderName(newName) as? LiteAppValidators.FolderValidationResult.Valid)
            ?.normalized
            ?: return@withContext false
        database.transactionWithResult {
            val existingFolders = liteAppQueries.getAllFolders().executeAsList()
            if (existingFolders.none { it._id == folderId }) return@transactionWithResult false
            if (existingFolders.any { it._id != folderId && it.name.trim().equals(validName, ignoreCase = true) }) {
                return@transactionWithResult false
            }
            liteAppQueries.updateFolderName(name = validName, id = folderId)
            true
        }
    }

    /** Deletes folder [folderId], cascading only `LiteAppFolder` rows so member Lite-Apps return to Home. */
    suspend fun deleteFolder(folderId: Long) {
        withContext(ioDispatcher) {
            liteAppQueries.deleteFolderById(folderId)
        }
    }

    /**
     * Moves [liteAppKey] into [folderId], or ungroups it back to Home when [folderId] is `null`.
     * Returns `false` if [liteAppKey] is `DEFAULT`, absent, or if a non-null [folderId] does not exist.
     */
    suspend fun setLiteAppFolder(liteAppKey: String, folderId: Long?): Boolean = withContext(ioDispatcher) {
        if (liteAppKey == DEFAULT_LITE_APP_KEY) return@withContext false
        database.transactionWithResult {
            if (liteAppQueries.findLiteAppByKey(liteAppKey).executeAsOneOrNull() == null) {
                return@transactionWithResult false
            }
            if (folderId == null) {
                liteAppQueries.removeLiteAppFromFolder(liteAppKey)
                return@transactionWithResult true
            }
            if (liteAppQueries.findFolderById(folderId).executeAsOneOrNull() == null) {
                return@transactionWithResult false
            }
            val current = liteAppQueries.getFolderMembershipForLiteApp(liteAppKey).executeAsOneOrNull()
            if (current?.folderId == folderId) return@transactionWithResult true
            val nextOrder = liteAppQueries.getMaxFolderMemberOrder(folderId).executeAsOne() + 1L
            liteAppQueries.upsertLiteAppFolder(
                liteAppKey = liteAppKey,
                folderId = folderId,
                displayOrder = nextOrder,
            )
            true
        }
    }

    /**
     * Atomically replaces the membership of [folderId] with [orderedMemberKeys], preserving
     * relative order for retained members and moving apps out of any previous folder.
     * Returns `false` if [folderId] does not exist.
     */
    suspend fun setFolderMembers(folderId: Long, orderedMemberKeys: List<String>): Boolean = withContext(ioDispatcher) {
        database.transactionWithResult {
            if (liteAppQueries.findFolderById(folderId).executeAsOneOrNull() == null) {
                return@transactionWithResult false
            }
            val validExistingKeys = if (orderedMemberKeys.isEmpty()) {
                emptySet()
            } else {
                liteAppQueries.liteAppsForHome().executeAsList()
                    .map { it.key }
                    .toSet()
            }
            val desiredSet = orderedMemberKeys.asSequence()
                .filter { it != DEFAULT_LITE_APP_KEY && it in validExistingKeys }
                .toCollection(linkedSetOf())
            val currentInFolder = liteAppQueries.getFolderMembersByFolderId(folderId).executeAsList()
            for (existing in currentInFolder) {
                if (existing.liteAppKey !in desiredSet) {
                    liteAppQueries.removeLiteAppFromFolder(existing.liteAppKey)
                }
            }
            desiredSet.forEachIndexed { index, key ->
                liteAppQueries.upsertLiteAppFolder(
                    liteAppKey = key,
                    folderId = folderId,
                    displayOrder = index.toLong(),
                )
            }
            true
        }
    }

    /** Persists contiguous `0..M-1` display order for members belonging to [folderId] inside one transaction. */
    suspend fun reorderFolderMembers(folderId: Long, orderedMemberKeys: List<String>) {
        withContext(ioDispatcher) {
            if (orderedMemberKeys.isEmpty()) return@withContext
            database.transaction {
                val membersOfFolder = liteAppQueries.getFolderMembersByFolderId(folderId).executeAsList()
                    .asSequence()
                    .map { it.liteAppKey }
                    .toSet()
                orderedMemberKeys.asSequence()
                    .filter { it in membersOfFolder }
                    .distinct()
                    .forEachIndexed { index, key ->
                        liteAppQueries.updateLiteAppFolderOrder(
                            displayOrder = index.toLong(),
                            liteAppKey = key,
                        )
                    }
            }
        }
    }

    /** Persists contiguous `0..N-1` root Home display order across mixed folders and loose Lite-Apps. */
    suspend fun reorderHomeEntries(orderedEntries: List<HomeOrderEntry>) {
        withContext(ioDispatcher) {
            if (orderedEntries.isEmpty()) return@withContext
            database.transaction {
                orderedEntries.forEachIndexed { index, entry ->
                    when (entry) {
                        is HomeOrderEntry.LiteApp ->
                            liteAppQueries.updateDisplayOrder(displayOrder = index.toLong(), key = entry.key)
                        is HomeOrderEntry.Folder ->
                            liteAppQueries.updateFolderDisplayOrder(displayOrder = index.toLong(), id = entry.folderId)
                    }
                }
            }
        }
    }

    /** Returns all UserScript references attached to [liteAppKey]. */
    suspend fun getUserScriptsForLiteApp(liteAppKey: String): List<UserScriptRef> = withContext(ioDispatcher) {
        liteAppQueries.getUserScriptsForLiteApp(liteAppKey).executeAsList()
    }

    /** Attaches [script] to Lite-App [liteAppKey], ignoring duplicates. */
    suspend fun addUserScriptToLiteApp(liteAppKey: String, script: UserScriptRef) {
        withContext(ioDispatcher) {
            liteAppQueries.addUserScriptToLiteApp(liteAppKey = liteAppKey, userScriptFile = script)
        }
    }

    /** Detaches [script] from Lite-App [liteAppKey]. */
    suspend fun removeUserScriptFromLiteApp(liteAppKey: String, script: UserScriptRef) {
        withContext(ioDispatcher) {
            liteAppQueries.removeUserScriptFromLiteApp(liteAppKey = liteAppKey, userScriptFile = script)
        }
    }

    /** Returns an atomic mapping of each attached UserScript filename to non-`DEFAULT` Lite-App keys. */
    suspend fun getUserScriptAttachmentsByFileName(): Map<String, Set<String>> = withContext(ioDispatcher) {
        val result = linkedMapOf<String, MutableSet<String>>()
        for (row in liteAppQueries.getAllNonDefaultUserScriptAttachments().executeAsList()) {
            result.getOrPut(row.userScriptFile.fileName) { linkedSetOf() }.add(row.liteAppKey)
        }
        result.mapValues { (_, keys) -> keys.toSet() }
    }

    /** Detaches [script] from all persisted Lite-Apps (including `DEFAULT`) inside one statement. */
    suspend fun removeUserScriptFromAllLiteApps(script: UserScriptRef) {
        withContext(ioDispatcher) {
            liteAppQueries.removeUserScriptFromAllLiteApps(userScriptFile = script)
        }
    }

    /** Returns an export snapshot for non-`DEFAULT` Lite-App [key], or `null` if reserved or absent. */
    suspend fun getLiteAppExportBundle(key: String): LiteAppExportBundle? = withContext(ioDispatcher) {
        if (key.isBlank() || key.equals(DEFAULT_LITE_APP_KEY, ignoreCase = true)) {
            return@withContext null
        }
        database.transactionWithResult {
            val app = liteAppQueries.findLiteAppByKey(key).executeAsOneOrNull()?.toDomain()
                ?: return@transactionWithResult null
            buildExportBundleLocked(app)
        }
    }

    /** Returns export snapshots for all persisted non-`DEFAULT` Lite-Apps using constant batch queries. */
    suspend fun getAllLiteAppExportBundles(): List<LiteAppExportBundle> = withContext(ioDispatcher) {
        database.transactionWithResult {
            val apps = liteAppQueries.getAllLiteApps().executeAsList().map { it.toDomain() }
            if (apps.isEmpty()) return@transactionWithResult emptyList()

            val endpointsByKey = liteAppQueries.getAllEndpointsForNonDefaultLiteApps()
                .executeAsList()
                .groupBy({ it.liteAppKey }, { it.toDomain() })
            val tagNamesByKey = liteAppQueries.getAllTagNamesForNonDefaultLiteApps()
                .executeAsList()
                .groupBy({ it.liteAppKey }, { it.name })
            val userScriptsByKey = liteAppQueries.getAllNonDefaultUserScriptAttachments()
                .executeAsList()
                .groupBy({ it.liteAppKey }, { it.userScriptFile })
            val sandboxMetadataBySandbox = sandboxMetadataQueries.getAll()
                .executeAsList()
                .map { it.toDomain() }
                .associateBy { it.sandbox }
            val customProfilesById = sandboxPoliciesQueries.getAllCustomProfiles()
                .executeAsList()
                .map { it.toDomain() }
                .associateBy { it.profileId }
            val policiesByStorageKey = sandboxPoliciesQueries.getAllPolicies()
                .executeAsList()
                .mapNotNull { it.toDomainOrNull() }
                .associateBy { it.sandboxId.storageKey }
            val enabledDomainRulesByStorageKey = sandboxPoliciesQueries.getAllDomainRules()
                .executeAsList()
                .asSequence()
                .filter { it.enabled != 0L }
                .mapNotNull { it.toDomainOrNull() }
                .groupBy { it.sandboxId.storageKey }
            val folderNameByKey = liteAppQueries.getAllFolderNamesForNonDefaultLiteApps()
                .executeAsList()
                .associate { it.liteAppKey to it.name }

            apps.map { app ->
                val sandbox = Sandbox.fromProcessSuffix(app.sandbox.orEmpty())
                val sandboxId = SandboxId.parseOrDefault(app.sandbox)
                val sandboxMetadata = if (sandbox.colorName != null) {
                    sandboxMetadataBySandbox[sandbox]
                        ?.takeIf { meta -> meta.label?.isNotBlank() == true || !meta.enabled }
                } else {
                    null
                }
                val customSandboxProfile = if (sandboxId is SandboxId.CustomProfile) {
                    customProfilesById[sandboxId.profileId]
                } else {
                    null
                }
                val defaultPolicy = SandboxPolicyValidator.normalizePolicy(SandboxPolicy(sandboxId = sandboxId))
                val sandboxPolicy = policiesByStorageKey[sandboxId.storageKey]
                    ?.takeIf { policy -> policy != defaultPolicy.copy(updatedAtMs = policy.updatedAtMs) }
                val sandboxDomainRules = if (SandboxPolicyValidator.isAllowedDomainRuleTarget(sandboxId)) {
                    enabledDomainRulesByStorageKey[sandboxId.storageKey].orEmpty()
                } else {
                    emptyList()
                }
                LiteAppExportBundle(
                    liteApp = app,
                    endpoints = endpointsByKey[app.key].orEmpty(),
                    tagNames = tagNamesByKey[app.key].orEmpty(),
                    userScripts = userScriptsByKey[app.key].orEmpty(),
                    sandboxMetadata = sandboxMetadata,
                    customSandboxProfile = customSandboxProfile,
                    sandboxPolicy = sandboxPolicy,
                    sandboxDomainRules = sandboxDomainRules,
                    folderName = folderNameByKey[app.key],
                )
            }
        }
    }

    /**
     * Atomically restores [bundle] into `litebox.db`, returning `false` if [bundle]'s key already exists
     * and [overwriteExisting] is `false`, or `true` when created/overwritten.
     *
     * Rejects reserved `DEFAULT` or invalid storage keys with [IllegalArgumentException].
     */
    suspend fun restoreLiteAppBundle(
        bundle: LiteAppRestoreBundle,
        overwriteExisting: Boolean,
    ): Boolean {
        val key = bundle.liteApp.key
        require(LiteAppValidators.isValidStorageKey(key)) {
            "Invalid Lite-App storage key for restore: '$key'"
        }
        return withContext(ioDispatcher) {
            database.transactionWithResult {
                val existing = liteAppQueries.findLiteAppByKey(key).executeAsOneOrNull()
                if (existing != null && !overwriteExisting) {
                    return@transactionWithResult false
                }

                val resolvedDisplayOrder = if (existing != null) {
                    bundle.liteApp.displayOrder ?: existing.displayOrder
                } else {
                    bundle.liteApp.displayOrder ?: nextDisplayOrderLocked()
                }
                val nowMs = System.currentTimeMillis()
                val (resolvedSandbox, targetSandboxId, fellBackToDefault) = resolveAndRestoreCustomProfileLocked(
                    bundle = bundle,
                    overwriteExisting = overwriteExisting,
                    nowMs = nowMs,
                )

                liteAppQueries.upsertLiteApp(
                    key = key,
                    name = bundle.liteApp.name,
                    startUrl = bundle.liteApp.startUrl,
                    sandbox = resolvedSandbox,
                    themeColorHex = bundle.liteApp.themeColorHex,
                    displayOrder = resolvedDisplayOrder,
                    priority = bundle.liteApp.priority,
                    settings = bundle.liteApp.settings,
                    permissions = bundle.liteApp.permissions,
                )

                if (existing != null) {
                    clearLiteAppChildrenLocked(key)
                }

                for (endpoint in bundle.endpoints) {
                    liteAppQueries.insertEndpoint(
                        liteAppKey = key,
                        role = endpoint.role,
                        url = endpoint.url,
                        enabled = if (endpoint.enabled) 1L else 0L,
                        name = endpoint.name,
                        selector = endpoint.selector,
                        displayOrder = endpoint.displayOrder,
                    )
                }

                attachRestoredTagsLocked(liteAppKey = key, rawTagNames = bundle.tagNames)
                attachRestoredFolderLocked(liteAppKey = key, rawFolderName = bundle.folderName)

                for (scriptRef in bundle.userScripts) {
                    if (scriptRef.fileName.isNotBlank()) {
                        liteAppQueries.addUserScriptToLiteApp(liteAppKey = key, userScriptFile = scriptRef)
                    }
                }

                restoreSandboxMetadataLocked(bundle = bundle, overwriteExisting = overwriteExisting)
                if (!fellBackToDefault) {
                    restoreSandboxPolicyAndRulesLocked(
                        bundle = bundle,
                        targetSandboxId = targetSandboxId,
                        overwriteExisting = overwriteExisting,
                        nowMs = nowMs,
                    )
                }

                true
            }.also { restored ->
                if (restored) {
                    onSandboxAssignmentMutated()
                }
            }
        }
    }

    private fun resolveAndRestoreCustomProfileLocked(
        bundle: LiteAppRestoreBundle,
        overwriteExisting: Boolean,
        nowMs: Long,
    ): Triple<String?, SandboxId, Boolean> {
        val rawSandbox = bundle.liteApp.sandbox
        val parsed = SandboxId.parse(rawSandbox)
        return when (parsed) {
            is SandboxId.CustomProfile -> {
                val existingProfile = sandboxPoliciesQueries.getCustomProfileById(parsed.profileId).executeAsOneOrNull()
                val bundleProfile = bundle.customSandboxProfile?.takeIf { it.profileId == parsed.profileId }
                val validName = bundleProfile?.let {
                    SandboxProfileValidator.validateDisplayName(it.displayName).getOrNull()
                }
                val validColor = bundleProfile?.let {
                    SandboxProfileValidator.normalizeHexColor(it.colorHex).getOrNull()
                }

                if (existingProfile != null) {
                    if (overwriteExisting && bundleProfile != null && validName != null && validColor != null) {
                        sandboxPoliciesQueries.updateCustomProfileDetails(
                            displayName = validName,
                            colorHex = validColor,
                            enabled = if (bundleProfile.enabled) 1L else 0L,
                            updatedAtMs = nowMs,
                            profileId = parsed.profileId,
                        )
                    }
                    Triple(parsed.profileId, parsed, false)
                } else {
                    val count = sandboxPoliciesQueries.countCustomProfiles().executeAsOne()
                    if (count < SandboxId.MAX_CUSTOM_PROFILES &&
                        bundleProfile != null &&
                        validName != null &&
                        validColor != null
                    ) {
                        val createdAt = if (bundleProfile.createdAtMs > 0L) bundleProfile.createdAtMs else nowMs
                        val updatedAt = if (bundleProfile.updatedAtMs > 0L) bundleProfile.updatedAtMs else nowMs
                        sandboxPoliciesQueries.upsertCustomProfile(
                            profileId = parsed.profileId,
                            displayName = validName,
                            colorHex = validColor,
                            enabled = if (bundleProfile.enabled) 1L else 0L,
                            createdAtMs = createdAt,
                            updatedAtMs = updatedAt,
                        )
                        Triple(parsed.profileId, parsed, false)
                    } else {
                        Triple(null, SandboxId.BuiltIn(Sandbox.DEFAULT), true)
                    }
                }
            }
            is SandboxId.BuiltIn -> Triple(rawSandbox, parsed, false)
            null -> Triple(null, SandboxId.BuiltIn(Sandbox.DEFAULT), false)
        }
    }

    private fun restoreSandboxPolicyAndRulesLocked(
        bundle: LiteAppRestoreBundle,
        targetSandboxId: SandboxId,
        overwriteExisting: Boolean,
        nowMs: Long,
    ) {
        bundle.sandboxPolicy?.let { incomingPolicy ->
            val validatedProxy = if (
                incomingPolicy.proxy != null &&
                SandboxPolicyValidator.supportsPerSandboxProxy(targetSandboxId)
            ) {
                SandboxPolicyValidator.validateProxy(incomingPolicy.proxy!!).getOrNull()
            } else {
                null
            }
            val normalizedPolicy = SandboxPolicyValidator.normalizePolicy(
                incomingPolicy.copy(
                    sandboxId = targetSandboxId,
                    proxy = validatedProxy,
                ),
            )
            val existingPolicy = sandboxPoliciesQueries.getPolicyBySandboxId(targetSandboxId.storageKey)
                .executeAsOneOrNull()
            if (existingPolicy == null || overwriteExisting) {
                sandboxPoliciesQueries.upsertPolicyDomain(normalizedPolicy, updatedAtMs = nowMs)
            }
        }

        if (bundle.sandboxDomainRules.isEmpty() || !SandboxPolicyValidator.isAllowedDomainRuleTarget(targetSandboxId)) {
            return
        }

        val existingRules = sandboxPoliciesQueries.getAllDomainRules().executeAsList()
        var totalCount = existingRules.size
        var sandboxCount = existingRules.count { it.sandboxId == targetSandboxId.storageKey }
        val ownerByHost = HashMap<String, String>(existingRules.size)
        for (row in existingRules) {
            ownerByHost[row.hostPattern] = row.sandboxId
        }

        for (rawRule in bundle.sandboxDomainRules) {
            val normalizedHost = DomainUserAgentRuleValidator
                .normalizeAndValidateHostPattern(rawRule.hostPattern)
                .getOrNull() ?: continue
            val existingOwner = ownerByHost[normalizedHost]
            if (existingOwner != null && existingOwner != targetSandboxId.storageKey) {
                continue
            }
            if (existingOwner == targetSandboxId.storageKey) {
                if (overwriteExisting) {
                    sandboxPoliciesQueries.setDomainRuleEnabled(
                        enabled = if (rawRule.enabled) 1L else 0L,
                        updatedAtMs = nowMs,
                        hostPattern = normalizedHost,
                    )
                }
                continue
            }
            if (totalCount >= SandboxDomainRule.MAX_DOMAIN_RULES ||
                sandboxCount >= SandboxDomainRule.MAX_RULES_PER_SANDBOX
            ) {
                break
            }
            sandboxPoliciesQueries.upsertDomainRule(
                hostPattern = normalizedHost,
                sandboxId = targetSandboxId.storageKey,
                enabled = if (rawRule.enabled) 1L else 0L,
                createdAtMs = nowMs,
                updatedAtMs = nowMs,
            )
            totalCount++
            sandboxCount++
            ownerByHost[normalizedHost] = targetSandboxId.storageKey
        }
    }

    private fun restoreSandboxMetadataLocked(
        bundle: LiteAppRestoreBundle,
        overwriteExisting: Boolean,
    ) {
        val meta = bundle.sandboxMetadata ?: return
        if (meta.sandbox.colorName == null) return
        if (Sandbox.fromProcessSuffix(bundle.liteApp.sandbox.orEmpty()) != meta.sandbox) return

        val cleanLabel = meta.label?.trim()?.takeIf { it.isNotEmpty() }
        val existingMeta = sandboxMetadataQueries.getByName(meta.sandbox.suffix).executeAsOneOrNull()
        when {
            existingMeta == null -> {
                sandboxMetadataQueries.upsert(
                    sandboxName = meta.sandbox.suffix,
                    label = cleanLabel,
                    enabled = if (meta.enabled) 1L else 0L,
                )
            }
            overwriteExisting -> {
                sandboxMetadataQueries.upsert(
                    sandboxName = meta.sandbox.suffix,
                    label = cleanLabel ?: existingMeta.label,
                    enabled = if (meta.enabled) 1L else 0L,
                )
            }
            existingMeta.label.isNullOrBlank() && cleanLabel != null -> {
                sandboxMetadataQueries.updateLabel(
                    label = cleanLabel,
                    sandboxName = meta.sandbox.suffix,
                )
            }
        }
    }

    private fun buildExportBundleLocked(app: LiteApp): LiteAppExportBundle {
        val sandbox = Sandbox.fromProcessSuffix(app.sandbox.orEmpty())
        val sandboxId = SandboxId.parseOrDefault(app.sandbox)
        val sandboxMetadata = if (sandbox.colorName != null) {
            sandboxMetadataQueries.getByName(sandbox.suffix)
                .executeAsOneOrNull()
                ?.toDomain()
                ?.takeIf { meta -> meta.label?.isNotBlank() == true || !meta.enabled }
        } else {
            null
        }
        val customSandboxProfile = if (sandboxId is SandboxId.CustomProfile) {
            sandboxPoliciesQueries.getCustomProfileById(sandboxId.profileId)
                .executeAsOneOrNull()
                ?.toDomain()
        } else {
            null
        }
        val defaultPolicy = SandboxPolicyValidator.normalizePolicy(SandboxPolicy(sandboxId = sandboxId))
        val sandboxPolicy = sandboxPoliciesQueries.getPolicyBySandboxId(sandboxId.storageKey)
            .executeAsOneOrNull()
            ?.toDomainOrNull()
            ?.takeIf { policy -> policy != defaultPolicy.copy(updatedAtMs = policy.updatedAtMs) }
        val sandboxDomainRules = if (SandboxPolicyValidator.isAllowedDomainRuleTarget(sandboxId)) {
            sandboxPoliciesQueries.getEnabledDomainRulesForSandbox(sandboxId.storageKey)
                .executeAsList()
                .mapNotNull { it.toDomainOrNull() }
        } else {
            emptyList()
        }

        return LiteAppExportBundle(
            liteApp = app,
            endpoints = liteAppQueries.getAllEndpointsForLiteApp(app.key).executeAsList().map { it.toDomain() },
            tagNames = liteAppQueries.getTagNamesForLiteApp(app.key).executeAsList(),
            userScripts = liteAppQueries.getUserScriptsForLiteApp(app.key).executeAsList(),
            sandboxMetadata = sandboxMetadata,
            customSandboxProfile = customSandboxProfile,
            sandboxPolicy = sandboxPolicy,
            sandboxDomainRules = sandboxDomainRules,
            folderName = liteAppQueries.getFolderNameForLiteApp(app.key).executeAsOneOrNull(),
        )
    }

    private fun nextDisplayOrderLocked(): Long =
        liteAppQueries.getMaxDisplayOrder().executeAsOne() + 1L

    private fun clearLiteAppChildrenLocked(liteAppKey: String) {
        liteAppQueries.deleteEndpointsForLiteApp(liteAppKey)
        liteAppQueries.deleteTagsForLiteApp(liteAppKey)
        liteAppQueries.deleteUserScriptsForLiteApp(liteAppKey)
        liteAppQueries.removeLiteAppFromFolder(liteAppKey)
    }

    private fun attachRestoredFolderLocked(
        liteAppKey: String,
        rawFolderName: String?,
    ) {
        val validName = rawFolderName
            ?.let { (LiteAppValidators.validateFolderName(it) as? LiteAppValidators.FolderValidationResult.Valid)?.normalized }
            ?: return
        val existingFolders = liteAppQueries.getAllFolders().executeAsList()
        val matched = existingFolders.firstOrNull { it.name.trim().equals(validName, ignoreCase = true) }
        val folderId = if (matched != null) {
            matched._id
        } else {
            val nextOrder = maxOf(
                liteAppQueries.getMaxDisplayOrder().executeAsOne(),
                liteAppQueries.getMaxFolderDisplayOrder().executeAsOne(),
            ) + 1L
            liteAppQueries.insertFolder(name = validName, displayOrder = nextOrder)
            liteAppQueries.lastInsertRowId().executeAsOne()
        }
        val memberOrder = liteAppQueries.getMaxFolderMemberOrder(folderId).executeAsOne() + 1L
        liteAppQueries.upsertLiteAppFolder(
            liteAppKey = liteAppKey,
            folderId = folderId,
            displayOrder = memberOrder,
        )
    }

    private fun attachRestoredTagsLocked(
        liteAppKey: String,
        rawTagNames: List<String>,
    ) {
        val knownTags = liteAppQueries.getAllTags().executeAsList().toMutableList()
        var nextTagOrder = (knownTags.mapNotNull { it.displayOrder }.maxOrNull() ?: -1L) + 1L

        for (rawName in rawTagNames) {
            val trimmedName = rawName.trim()
            if (trimmedName.isEmpty()) continue

            val existingTag = knownTags.firstOrNull {
                it.name.trim().equals(trimmedName, ignoreCase = true)
            }
            val tagId = if (existingTag != null) {
                existingTag._id
            } else {
                liteAppQueries.insertTag(name = trimmedName, displayOrder = nextTagOrder)
                nextTagOrder += 1L
                val refreshed = liteAppQueries.getAllTags().executeAsList()
                knownTags.clear()
                knownTags.addAll(refreshed)
                refreshed.firstOrNull { it.name.trim().equals(trimmedName, ignoreCase = true) }?._id
                    ?: continue
            }
            liteAppQueries.addTagToLiteApp(liteAppKey = liteAppKey, tagId = tagId)
        }
    }

    /** Stores or overwrites a one-shot [PendingUrlAction] keyed by [PendingUrlAction.liteAppKey]. */
    suspend fun putPendingUrl(action: PendingUrlAction) {
        withContext(ioDispatcher) {
            pendingUrlQueries.upsert(
                liteAppKey = action.liteAppKey,
                url = action.url,
                navigateToSettings = if (action.navigateToSettings) 1L else 0L,
            )
        }
    }

    /** Atomically reads and deletes any pending URL action for [liteAppKey] inside one transaction. */
    suspend fun consumePendingUrl(liteAppKey: String): PendingUrlAction? = withContext(ioDispatcher) {
        database.transactionWithResult {
            val row = pendingUrlQueries.getByKey(liteAppKey).executeAsOneOrNull()
                ?: return@transactionWithResult null
            pendingUrlQueries.deleteByKey(liteAppKey)
            PendingUrlAction(
                liteAppKey = row.liteAppKey,
                url = row.url,
                navigateToSettings = row.navigateToSettings == 1L,
            )
        }
    }

    /** Returns persisted metadata records for customized isolation sandboxes. */
    suspend fun getSandboxMetadata(): List<SandboxMetadata> = withContext(ioDispatcher) {
        sandboxMetadataQueries.getAll().executeAsList().map { it.toDomain() }
    }

    /** Inserts or updates [metadata] for a sandbox isolation profile. */
    suspend fun upsertSandboxMetadata(metadata: SandboxMetadata) {
        withContext(ioDispatcher) {
            sandboxMetadataQueries.upsert(
                sandboxName = metadata.sandbox.suffix,
                label = metadata.label,
                enabled = if (metadata.enabled) 1L else 0L,
            )
        }
    }

    /** Updates the display [label] for [sandbox], inserting an enabled row if absent. */
    suspend fun updateSandboxLabel(sandbox: Sandbox, label: String?) {
        withContext(ioDispatcher) {
            sandboxMetadataQueries.upsertLabel(
                sandboxName = sandbox.suffix,
                label = label,
            )
        }
    }

    /** Updates whether [sandbox] is enabled while preserving any existing custom label. */
    suspend fun setSandboxEnabled(sandbox: Sandbox, enabled: Boolean) {
        withContext(ioDispatcher) {
            database.transaction {
                val existing = sandboxMetadataQueries.getByName(sandbox.suffix).executeAsOneOrNull()
                sandboxMetadataQueries.upsert(
                    sandboxName = sandbox.suffix,
                    label = existing?.label,
                    enabled = if (enabled) 1L else 0L,
                )
            }
        }
    }

    /** Rebuilds and compacts `litebox.db` via `VACUUM` outside any transaction. */
    suspend fun vacuum() {
        withContext(ioDispatcher) {
            driver.execute(null, "VACUUM", 0)
        }
    }
}

private fun DbLiteApp.toDomain(): LiteApp = LiteApp(
    id = _id,
    key = key,
    name = name,
    startUrl = startUrl,
    sandbox = sandbox,
    themeColorHex = themeColorHex,
    displayOrder = displayOrder,
    priority = priority,
    settings = settings ?: CoreWebViewSettings(),
    permissions = permissions ?: Permissions(),
)

private fun LiteAppSubset.toSummary(): LiteAppSummary = LiteAppSummary(
    key = key,
    name = name,
    startUrl = startUrl,
    sandbox = sandbox,
    displayOrder = displayOrder,
    themeColorHex = themeColorHex,
)

private fun DbEndpoint.toDomain(): Endpoint = Endpoint(
    id = _id,
    liteAppKey = liteAppKey,
    role = role,
    url = url,
    enabled = (enabled ?: 1L) != 0L,
    name = name,
    selector = selector,
    displayOrder = displayOrder,
)

private fun DbTag.toDomain(): Tag = Tag(
    id = _id,
    name = name,
    displayOrder = displayOrder,
)

private fun DbFolder.toDomain(): Folder = Folder(
    id = _id,
    name = name,
    displayOrder = displayOrder,
)

private fun DbLiteAppFolder.toDomain(): LiteAppFolderMembership = LiteAppFolderMembership(
    liteAppKey = liteAppKey,
    folderId = folderId,
    displayOrder = displayOrder,
)

private fun DbSandboxMetadata.toDomain(): SandboxMetadata = SandboxMetadata(
    sandbox = Sandbox.fromProcessSuffix(sandboxName),
    label = label,
    enabled = (enabled ?: 1L) != 0L,
)
