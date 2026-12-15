package ai.id.vasperalabs.litebox.routing

import android.app.ActivityManager
import android.content.Context
import ai.id.vasperalabs.litebox.AdminActivity
import ai.id.vasperalabs.litebox.BrowserActivity
import ai.id.vasperalabs.litebox.BrowserActivityAmber
import ai.id.vasperalabs.litebox.BrowserActivityAquamarine
import ai.id.vasperalabs.litebox.BrowserActivityBlue
import ai.id.vasperalabs.litebox.BrowserActivityBrick
import ai.id.vasperalabs.litebox.BrowserActivityBrown
import ai.id.vasperalabs.litebox.BrowserActivityCrimson
import ai.id.vasperalabs.litebox.BrowserActivityCyan
import ai.id.vasperalabs.litebox.BrowserActivityGreen
import ai.id.vasperalabs.litebox.BrowserActivityIndigo
import ai.id.vasperalabs.litebox.BrowserActivityLavender
import ai.id.vasperalabs.litebox.BrowserActivityLime
import ai.id.vasperalabs.litebox.BrowserActivityOlive
import ai.id.vasperalabs.litebox.BrowserActivityOrange
import ai.id.vasperalabs.litebox.BrowserActivityPink
import ai.id.vasperalabs.litebox.BrowserActivityPurple
import ai.id.vasperalabs.litebox.BrowserActivityRed
import ai.id.vasperalabs.litebox.BrowserActivityTangerine
import ai.id.vasperalabs.litebox.BrowserActivityTeal
import ai.id.vasperalabs.litebox.BrowserActivityViolet
import ai.id.vasperalabs.litebox.BrowserActivityYellow
import ai.id.vasperalabs.litebox.IncognitoActivity
import ai.id.vasperalabs.litebox.ShareActivity
import ai.id.vasperalabs.litebox.WebActivity
import ai.id.vasperalabs.litebox.WidgetConfigActivity
import ai.id.vasperalabs.litebox.core.model.LaunchIntentExtras
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId

/** Maps each of the 22 [Sandbox] isolation profiles to its dedicated manifest Activity and manages browser AppTasks. */
object SandboxActivityMapper {
    /** Non-browser Activity class names ignored when inspecting or closing `ActivityManager.appTasks`. */
    val IGNORED_NON_BROWSER_ACTIVITIES: Set<String> = setOf(
        AdminActivity::class.java.name,
        WidgetConfigActivity::class.java.name,
        ShareActivity::class.java.name,
        WebActivity::class.java.name,
    )

    private val CLASS_NAME_TO_SANDBOX: Map<String, Sandbox> =
        Sandbox.entries.associateBy { activityClassFor(it).name }

    /** Returns the process-isolated [BrowserActivity] subclass assigned to [sandbox]. */
    fun activityClassFor(sandbox: Sandbox): Class<out BrowserActivity> = when (sandbox) {
        Sandbox.DEFAULT -> BrowserActivity::class.java
        Sandbox.INCOGNITO -> IncognitoActivity::class.java
        Sandbox.RED -> BrowserActivityRed::class.java
        Sandbox.GREEN -> BrowserActivityGreen::class.java
        Sandbox.BLUE -> BrowserActivityBlue::class.java
        Sandbox.PURPLE -> BrowserActivityPurple::class.java
        Sandbox.YELLOW -> BrowserActivityYellow::class.java
        Sandbox.PINK -> BrowserActivityPink::class.java
        Sandbox.ORANGE -> BrowserActivityOrange::class.java
        Sandbox.BROWN -> BrowserActivityBrown::class.java
        Sandbox.LIME -> BrowserActivityLime::class.java
        Sandbox.CYAN -> BrowserActivityCyan::class.java
        Sandbox.CRIMSON -> BrowserActivityCrimson::class.java
        Sandbox.VIOLET -> BrowserActivityViolet::class.java
        Sandbox.LAVENDER -> BrowserActivityLavender::class.java
        Sandbox.OLIVE -> BrowserActivityOlive::class.java
        Sandbox.INDIGO -> BrowserActivityIndigo::class.java
        Sandbox.TEAL -> BrowserActivityTeal::class.java
        Sandbox.AQUAMARINE -> BrowserActivityAquamarine::class.java
        Sandbox.BRICK -> BrowserActivityBrick::class.java
        Sandbox.AMBER -> BrowserActivityAmber::class.java
        Sandbox.TANGERINE -> BrowserActivityTangerine::class.java
    }

    /** Resolves a task's Activity [className] back to its [Sandbox], or `null` for non-browser activities. */
    fun sandboxForActivityClassName(className: String?): Sandbox? =
        className?.let { CLASS_NAME_TO_SANDBOX[it] }

    /** Returns `true` only when [className] identifies one of the 22 browser/sandbox/incognito Activities. */
    fun isBrowserTaskComponent(className: String?): Boolean =
        className != null &&
            className !in IGNORED_NON_BROWSER_ACTIVITIES &&
            className in CLASS_NAME_TO_SANDBOX

    /** Groups active browser, sandbox, and incognito task counts by [Sandbox], ignoring non-browser Activities. */
    fun buildActiveTasksSnapshot(componentClassNames: List<String?>): Map<Sandbox, Int> =
        buildActiveTasksSnapshotWithCategories(componentClassNames.map { it to emptySet() })

    /**
     * Groups active built-in browser, sandbox, and incognito task counts by [Sandbox], excluding
     * `CustomProfile`-tagged `BrowserActivity` tasks from [Sandbox.DEFAULT] and ignoring non-browser Activities.
     */
    fun buildActiveTasksSnapshotWithCategories(
        tasks: List<Pair<String?, Set<String>>>,
    ): Map<Sandbox, Int> {
        if (tasks.isEmpty()) return emptyMap()
        val counts = LinkedHashMap<Sandbox, Int>()
        for ((className, categories) in tasks) {
            if (!isBrowserTaskComponent(className)) continue
            val sandbox = sandboxForActivityClassName(className) ?: continue
            if (sandbox == Sandbox.DEFAULT && isCustomProfileCategory(categories)) continue
            counts[sandbox] = (counts[sandbox] ?: 0) + 1
        }
        return counts
    }

    /** Extracts the `<routeKey>` from a `"litebox.sandbox:<routeKey>"` task category, or `null`. */
    fun extractTaskSandboxKey(categories: Set<String>): String? =
        categories.firstOrNull { it.startsWith(LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX) }
            ?.removePrefix(LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    /** Returns `true` when [categories] carries a `litebox.sandbox:profile.*` tag (or matches [profileId]). */
    fun isCustomProfileCategory(
        categories: Set<String>,
        profileId: String? = null,
    ): Boolean {
        val taskKey = extractTaskSandboxKey(categories) ?: return false
        return if (profileId != null) {
            taskKey == profileId
        } else {
            taskKey.startsWith(SandboxId.CUSTOM_PROFILE_PREFIX)
        }
    }

    /** Counts active `BrowserActivity` tasks belonging to built-in [sandbox] (excluding `CustomProfile` tasks from `DEFAULT`). */
    fun countSandboxTasks(
        tasks: List<Pair<String?, Set<String>>>,
        sandbox: Sandbox,
    ): Int {
        var count = 0
        for ((className, categories) in tasks) {
            if (shouldCloseTaskForSandbox(className, categories, sandbox)) {
                count++
            }
        }
        return count
    }

    /** Counts active `BrowserActivity` tasks belonging to built-in [sandbox] via [activityManager]. */
    fun countSandboxTasks(activityManager: ActivityManager, sandbox: Sandbox): Int =
        countSandboxTasks(
            tasks = readAppTasksSafely(activityManager).map { task ->
                extractTaskComponentClassName(task) to extractTaskCategories(task)
            },
            sandbox = sandbox,
        )

    /** Counts active `BrowserActivity` tasks belonging to built-in [sandbox] using [context]. */
    fun countSandboxTasks(context: Context, sandbox: Sandbox): Int {
        val am = (context.applicationContext ?: context).getSystemService(ActivityManager::class.java) ?: return 0
        return countSandboxTasks(am, sandbox)
    }

    /** Counts active `BrowserActivity` tasks tagged for custom container [profileId] from task snapshots. */
    fun countCustomProfileTasks(
        tasks: List<Pair<String?, Set<String>>>,
        profileId: String,
    ): Int {
        if (!SandboxId.isValidCustomProfileId(profileId)) return 0
        var count = 0
        for ((className, categories) in tasks) {
            if (shouldCloseTaskForCustomProfile(className, categories, profileId)) {
                count++
            }
        }
        return count
    }

    /** Counts active `BrowserActivity` tasks tagged for custom container [profileId] via [activityManager]. */
    fun countCustomProfileTasks(activityManager: ActivityManager, profileId: String): Int =
        countCustomProfileTasks(
            tasks = readAppTasksSafely(activityManager).map { task ->
                extractTaskComponentClassName(task) to extractTaskCategories(task)
            },
            profileId = profileId,
        )

    /** Counts active `BrowserActivity` tasks tagged for custom container [profileId] using [context]. */
    fun countCustomProfileTasks(context: Context, profileId: String): Int {
        val am = (context.applicationContext ?: context).getSystemService(ActivityManager::class.java) ?: return 0
        return countCustomProfileTasks(am, profileId)
    }

    /** Returns `true` when a task with [className] and [categories] belongs to built-in [targetSandbox] (excluding CustomProfiles from `DEFAULT`). */
    fun shouldCloseTaskForSandbox(
        className: String?,
        categories: Set<String>,
        targetSandbox: Sandbox,
    ): Boolean {
        if (!isBrowserTaskComponent(className)) return false
        val taskSandbox = sandboxForActivityClassName(className) ?: return false
        if (taskSandbox != targetSandbox) return false
        if (targetSandbox == Sandbox.DEFAULT && isCustomProfileCategory(categories)) return false
        return true
    }

    /** Returns `true` when a task with [className] and [categories] belongs to custom container [profileId] (never non-browser Activities). */
    fun shouldCloseTaskForCustomProfile(
        className: String?,
        categories: Set<String>,
        profileId: String,
    ): Boolean {
        if (!SandboxId.isValidCustomProfileId(profileId)) return false
        if (!isBrowserTaskComponent(className)) return false
        if (sandboxForActivityClassName(className) != Sandbox.DEFAULT) return false
        return isCustomProfileCategory(categories, profileId = profileId)
    }

    /** Returns counts of currently active browser tasks per [Sandbox] via [activityManager]. */
    fun snapshotActiveTasks(activityManager: ActivityManager): Map<Sandbox, Int> =
        buildActiveTasksSnapshotWithCategories(
            readAppTasksSafely(activityManager).map { task ->
                extractTaskComponentClassName(task) to extractTaskCategories(task)
            },
        )

    /** Returns counts of currently active browser tasks per [Sandbox] using [context]. */
    fun snapshotActiveTasks(context: Context): Map<Sandbox, Int> {
        val am = (context.applicationContext ?: context).getSystemService(ActivityManager::class.java)
            ?: return emptyMap()
        return snapshotActiveTasks(am)
    }

    /** Counts currently active browser, sandbox, and incognito tasks via [activityManager]. */
    fun countActiveBrowserTasks(activityManager: ActivityManager): Int {
        val tasks = readAppTasksSafely(activityManager)
        var count = 0
        for (task in tasks) {
            if (isBrowserTaskComponent(extractTaskComponentClassName(task))) {
                count++
            }
        }
        return count
    }

    /** Finishes and removes all active browser, sandbox, and incognito tasks via [activityManager], returning the closed count. */
    fun closeActiveBrowserTasks(activityManager: ActivityManager): Int =
        closeMatchingBrowserTasks(activityManager) { _, _ -> true }

    /** Finishes and removes all active browser, sandbox, and incognito tasks using [context]. */
    fun closeActiveBrowserTasks(context: Context): Int {
        val am = (context.applicationContext ?: context).getSystemService(ActivityManager::class.java) ?: return 0
        return closeActiveBrowserTasks(am)
    }

    /** Finishes and removes active browser tasks belonging to built-in [sandbox] via [activityManager], returning the closed count. */
    fun closeSandboxTasks(activityManager: ActivityManager, sandbox: Sandbox): Int =
        closeMatchingBrowserTasks(activityManager) { className, categories ->
            shouldCloseTaskForSandbox(className, categories, sandbox)
        }

    /** Finishes and removes active browser tasks belonging to built-in [sandbox] using [context]. */
    fun closeSandboxTasks(context: Context, sandbox: Sandbox): Int {
        val am = (context.applicationContext ?: context).getSystemService(ActivityManager::class.java) ?: return 0
        return closeSandboxTasks(am, sandbox)
    }

    /** Finishes and removes active `BrowserActivity` tasks belonging to custom container [profileId] via [activityManager]. */
    fun closeCustomProfileTasks(activityManager: ActivityManager, profileId: String): Int =
        closeMatchingBrowserTasks(activityManager) { className, categories ->
            shouldCloseTaskForCustomProfile(className, categories, profileId)
        }

    /** Finishes and removes active `BrowserActivity` tasks belonging to custom container [profileId] using [context]. */
    fun closeCustomProfileTasks(context: Context, profileId: String): Int {
        val am = (context.applicationContext ?: context).getSystemService(ActivityManager::class.java) ?: return 0
        return closeCustomProfileTasks(am, profileId)
    }

    private fun closeMatchingBrowserTasks(
        activityManager: ActivityManager,
        predicate: (className: String?, categories: Set<String>) -> Boolean,
    ): Int {
        val tasks = readAppTasksSafely(activityManager)
        var closedCount = 0
        for (task in tasks) {
            try {
                val className = extractTaskComponentClassName(task)
                if (!isBrowserTaskComponent(className)) continue
                val categories = extractTaskCategories(task)
                if (predicate(className, categories)) {
                    task.finishAndRemoveTask()
                    closedCount++
                }
            } catch (_: SecurityException) {
                // Restricted or concurrently removed task; continue closing remaining tasks.
            } catch (_: RuntimeException) {
                // Dead binder or transient RecentTaskInfo read error.
            }
        }
        return closedCount
    }

    internal fun readAppTasksSafely(activityManager: ActivityManager): List<ActivityManager.AppTask> =
        try {
            activityManager.appTasks.orEmpty()
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: RuntimeException) {
            emptyList()
        }

    private fun extractTaskComponentClassName(task: ActivityManager.AppTask): String? =
        try {
            task.taskInfo?.let { info ->
                info.baseIntent.component?.className ?: info.baseActivity?.className
            }
        } catch (_: SecurityException) {
            null
        } catch (_: RuntimeException) {
            null
        }

    private fun extractTaskCategories(task: ActivityManager.AppTask): Set<String> =
        try {
            task.taskInfo?.baseIntent?.categories?.toSet().orEmpty()
        } catch (_: SecurityException) {
            emptySet()
        } catch (_: RuntimeException) {
            emptySet()
        }
}
