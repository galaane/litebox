package ai.id.vasperalabs.litebox.routing

import android.app.Activity
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build
import android.os.Parcelable
import androidx.core.net.toUri
import androidx.webkit.WebViewFeature
import ai.id.vasperalabs.litebox.AdminActivity
import ai.id.vasperalabs.litebox.BrowserActivity
import ai.id.vasperalabs.litebox.ShareActivity
import ai.id.vasperalabs.litebox.WebActivity
import ai.id.vasperalabs.litebox.core.database.FeedRepository
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.model.BrowserDestination
import ai.id.vasperalabs.litebox.core.model.CompiledDomainContainmentIndex
import ai.id.vasperalabs.litebox.core.model.DEFAULT_LITE_APP_KEY
import ai.id.vasperalabs.litebox.core.model.DomainContainmentMatch
import ai.id.vasperalabs.litebox.core.model.LaunchIntentExtras
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.LiteAppHostMatcher
import ai.id.vasperalabs.litebox.core.model.LiteAppLaunchRequest
import ai.id.vasperalabs.litebox.core.model.LiteAppValidators
import ai.id.vasperalabs.litebox.core.model.PendingUrlAction
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.core.webview.DomainContainmentPolicyEvaluator
import ai.id.vasperalabs.litebox.core.webview.ExternalIntentSanitizer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import uniffi.litebox_core.CleanedUrlResult

/** Lightweight snapshot of an Android `ActivityManager.AppTask` used for JVM-testable task reuse decisions. */
data class AppTaskSnapshot(
    val componentClassName: String?,
    val categories: Set<String>,
    val dataHost: String?,
    val moveToFront: () -> Unit,
)

/** Abstraction reading active browser tasks for [MultiWindowRouter]. */
fun interface AppTaskGateway {
    fun getAppTasks(): List<AppTaskSnapshot>
}

/** Platform launcher abstraction dispatching resolved Browser and Admin destinations. */
interface ActivityLauncher {
    fun startBrowserActivity(
        targetClass: Class<out BrowserActivity>,
        url: String?,
        liteAppKey: String?,
        destination: BrowserDestination,
    )

    fun startBrowserActivity(
        targetClass: Class<out BrowserActivity>,
        url: String?,
        liteAppKey: String?,
        destination: BrowserDestination,
        sandboxIdRouteKey: String? = null,
        multiProfileFallbackNotice: Boolean = false,
        launchedExplicitlyByKey: Boolean = false,
    ) {
        startBrowserActivity(
            targetClass = targetClass,
            url = url,
            liteAppKey = liteAppKey,
            destination = destination,
        )
    }

    fun startAdminHome()
}

/** Result emitted by [MultiWindowRouter] describing the routing decision executed. */
sealed interface RouteOutcome {
    data object OpenedAdmin : RouteOutcome

    data object Rejected : RouteOutcome

    data class ReusedTask(
        val targetClass: Class<out BrowserActivity>,
        val liteAppKey: String?,
        val url: String?,
    ) : RouteOutcome

    data class LaunchedNewDocument(
        val targetClass: Class<out BrowserActivity>,
        val liteAppKey: String?,
        val url: String?,
        val destination: BrowserDestination,
    ) : RouteOutcome
}

/** Android `ActivityManager`-backed [AppTaskGateway] isolating Binder/Security exceptions. */
class AndroidAppTaskGateway(
    private val context: Context,
) : AppTaskGateway {
    override fun getAppTasks(): List<AppTaskSnapshot> {
        val activityManager = context.getSystemService(ActivityManager::class.java) ?: return emptyList()
        val tasks = SandboxActivityMapper.readAppTasksSafely(activityManager)

        return tasks.mapNotNull { appTask ->
            try {
                val info = appTask.taskInfo ?: return@mapNotNull null
                val baseIntent = info.baseIntent
                val componentClassName = baseIntent.component?.className ?: info.baseActivity?.className
                val categories = baseIntent.categories?.toSet().orEmpty()
                val dataHost = baseIntent.data?.host
                AppTaskSnapshot(
                    componentClassName = componentClassName,
                    categories = categories,
                    dataHost = dataHost,
                    moveToFront = {
                        try {
                            appTask.moveToFront()
                        } catch (_: SecurityException) {
                            // Ignore restricted or concurrently dismissed task.
                        } catch (_: RuntimeException) {
                            // Ignore dead binder during concurrent task teardown.
                        }
                    },
                )
            } catch (_: SecurityException) {
                null
            } catch (_: RuntimeException) {
                null
            }
        }
    }
}

/** Android [ActivityLauncher] constructing document-centric sandbox Intents and Admin launches. */
class AndroidActivityLauncher(
    private val context: Context,
) : ActivityLauncher {
    override fun startBrowserActivity(
        targetClass: Class<out BrowserActivity>,
        url: String?,
        liteAppKey: String?,
        destination: BrowserDestination,
    ) {
        startBrowserActivity(
            targetClass = targetClass,
            url = url,
            liteAppKey = liteAppKey,
            destination = destination,
            sandboxIdRouteKey = null,
            multiProfileFallbackNotice = false,
            launchedExplicitlyByKey = false,
        )
    }

    override fun startBrowserActivity(
        targetClass: Class<out BrowserActivity>,
        url: String?,
        liteAppKey: String?,
        destination: BrowserDestination,
        sandboxIdRouteKey: String?,
        multiProfileFallbackNotice: Boolean,
        launchedExplicitlyByKey: Boolean,
    ) {
        val cleanSandboxKey = sandboxIdRouteKey?.trim()?.takeIf { it.isNotEmpty() }
        val intent = Intent(context, targetClass).apply {
            action = Intent.ACTION_VIEW
            data = url?.let(Uri::parse)
            addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
            if (targetClass == BrowserActivity::class.java) {
                addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            }
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (liteAppKey != null) {
                addCategory(liteAppKey)
                putExtra(LaunchIntentExtras.EXTRA_LITE_APP_KEY, liteAppKey)
            }
            if (cleanSandboxKey != null) {
                addCategory("${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}$cleanSandboxKey")
                putExtra(LaunchIntentExtras.EXTRA_SANDBOX_ID, cleanSandboxKey)
            }
            if (multiProfileFallbackNotice) {
                putExtra(LaunchIntentExtras.EXTRA_MULTI_PROFILE_FALLBACK, true)
            }
            if (launchedExplicitlyByKey) {
                putExtra(LaunchIntentExtras.EXTRA_LAUNCHED_EXPLICITLY_BY_KEY, true)
            }
            if (url != null) {
                putExtra(LaunchIntentExtras.EXTRA_URL, url)
            }
            putExtra(LaunchIntentExtras.EXTRA_DESTINATION, destination.wireValue)
        }
        startActivityWithNewTaskFallback(context, intent)
    }

    override fun startAdminHome() {
        val intent = Intent(context, AdminActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        startActivityWithNewTaskFallback(context, intent)
    }
}

private fun startActivityWithNewTaskFallback(context: Context, intent: Intent) {
    try {
        context.startActivity(intent)
    } catch (notFound: ActivityNotFoundException) {
        throw notFound
    } catch (runtimeError: RuntimeException) {
        if ((intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) == 0) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } else {
            throw runtimeError
        }
    }
}

/**
 * Orchestrates LiteBox's multi-window routing: notification acks, tracking stripping, 3-tier PSL
 * host lookup, `PendingUrl` queuing, sandbox-accurate task reuse, and strict `:incognito` isolation.
 */
class MultiWindowRouter(
    private val liteAppRepository: LiteAppRepository,
    private val feedRepository: FeedRepository,
    private val prefsRepository: PrefsRepository,
    private val appTaskGateway: AppTaskGateway,
    private val activityLauncher: ActivityLauncher,
    private val effectiveTldPlusOneFn: (String) -> String? = { host ->
        RustCoreBridge.currentBlockerOrNull()?.effectiveTldPlusOne(host)
    },
    private val cleanUrlFn: (String) -> CleanedUrlResult = RustCoreBridge::cleanUrl,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val beforeSandboxLaunchReapFn: suspend (Sandbox) -> Unit = {},
    private val sandboxPolicyRepository: SandboxPolicyRepository? = null,
    private val domainContainmentEvaluatorProvider: (() -> DomainContainmentPolicyEvaluator)? = null,
    private val multiProfileSupportedProvider: () -> Boolean = { true },
) {
    /** Production Android constructor wiring [AndroidAppTaskGateway], [AndroidActivityLauncher], and `RustCoreBridge`. */
    constructor(
        context: Context,
        liteAppRepository: LiteAppRepository,
        feedRepository: FeedRepository,
        prefsRepository: PrefsRepository,
        appTaskGateway: AppTaskGateway = AndroidAppTaskGateway(context),
        activityLauncher: ActivityLauncher = AndroidActivityLauncher(context),
        effectiveTldPlusOneFn: (String) -> String? = { host ->
            RustCoreBridge.effectiveTldPlusOne(context, host)
        },
        cleanUrlFn: (String) -> CleanedUrlResult = RustCoreBridge::cleanUrl,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        clock: () -> Long = System::currentTimeMillis,
        beforeSandboxLaunchReapFn: suspend (Sandbox) -> Unit = {},
        sandboxPolicyRepository: SandboxPolicyRepository? = null,
        domainContainmentEvaluatorProvider: (() -> DomainContainmentPolicyEvaluator)? = null,
        multiProfileSupportedProvider: () -> Boolean = ::defaultMultiProfileSupported,
    ) : this(
        liteAppRepository = liteAppRepository,
        feedRepository = feedRepository,
        prefsRepository = prefsRepository,
        appTaskGateway = appTaskGateway,
        activityLauncher = activityLauncher,
        effectiveTldPlusOneFn = effectiveTldPlusOneFn,
        cleanUrlFn = cleanUrlFn,
        ioDispatcher = ioDispatcher,
        clock = clock,
        beforeSandboxLaunchReapFn = beforeSandboxLaunchReapFn,
        sandboxPolicyRepository = sandboxPolicyRepository,
        domainContainmentEvaluatorProvider = domainContainmentEvaluatorProvider,
        multiProfileSupportedProvider = multiProfileSupportedProvider,
    )

    /** Routes a parsed external/shortcut/notification [parsed] intent through LiteBox's security & sandbox pipeline. */
    suspend fun routeExternalIntent(parsed: ParsedWebIntent): RouteOutcome {
        if (parsed.urlResult is WebUrlValidationResult.RejectedUnsafeScheme) {
            return RouteOutcome.Rejected
        }

        val actionPlan = withContext(ioDispatcher) {
            acknowledgeNotificationBestEffort(parsed.notificationAck)

            if (parsed.urlResult is WebUrlValidationResult.OpenAdminHome) {
                return@withContext ResolvedAction.OpenAdmin
            }

            val explicitKeyLiteApp = parsed.explicitKey
                ?.let { liteAppRepository.getByKey(it) }
                ?.takeUnless { it.key == DEFAULT_LITE_APP_KEY }
            val urlFallbackLiteApp = if (explicitKeyLiteApp == null) {
                parsed.urlExtraFallback
                    ?.let { liteAppRepository.getByStartUrl(it) }
                    ?.takeUnless { it.key == DEFAULT_LITE_APP_KEY }
            } else {
                null
            }

            val candidateUrl = when (val result = parsed.urlResult) {
                is WebUrlValidationResult.Valid -> result.url
                WebUrlValidationResult.Empty -> {
                    val fallbackStartUrl = (explicitKeyLiteApp ?: urlFallbackLiteApp)
                        ?.startUrl
                        ?.let(::normalizeNavigableOrBlankUrl)
                    fallbackStartUrl ?: return@withContext ResolvedAction.Reject
                }
                WebUrlValidationResult.OpenAdminHome,
                is WebUrlValidationResult.RejectedUnsafeScheme,
                -> return@withContext ResolvedAction.Reject
            }

            prepareResolvedAction(
                explicitKeyLiteApp = explicitKeyLiteApp,
                urlFallbackLiteApp = urlFallbackLiteApp,
                candidateUrl = candidateUrl,
                destination = parsed.destination,
                forceIncognito = false,
                sandboxIdOverride = null,
            )
        }

        return executeResolvedAction(actionPlan)
    }

    /** Routes an internal [request] from Share, Shortcuts, or Browser UI through tracking/host/sandbox resolution. */
    suspend fun routeLaunchRequest(request: LiteAppLaunchRequest): RouteOutcome {
        val actionPlan = withContext(ioDispatcher) {
            val sanitizedKey = request.liteAppKey
                ?.trim()
                ?.takeIf { LiteAppValidators.isValidStorageKey(it) }
            val storedApp = sanitizedKey
                ?.let { liteAppRepository.getByKey(it) }
                ?.takeUnless { it.key == DEFAULT_LITE_APP_KEY }

            val requestUrl = request.url
            val candidateUrl = if (requestUrl != null) {
                normalizeNavigableOrBlankUrl(requestUrl) ?: return@withContext ResolvedAction.Reject
            } else {
                storedApp?.startUrl?.let(::normalizeNavigableOrBlankUrl) ?: return@withContext ResolvedAction.Reject
            }

            val parsedOverride = request.sandboxIdOverride
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let(SandboxId::parse)

            prepareResolvedAction(
                explicitKeyLiteApp = if (request.forceIncognito) null else storedApp,
                urlFallbackLiteApp = null,
                candidateUrl = candidateUrl,
                destination = request.destination,
                forceIncognito = request.forceIncognito,
                sandboxIdOverride = parsedOverride,
            )
        }

        return executeResolvedAction(actionPlan)
    }

    private suspend fun acknowledgeNotificationBestEffort(ack: NotificationAckPayload?) {
        if (ack == null || ack.entryIds.isEmpty()) return
        // Best-effort ack must never abort opening the tapped notification target.
        runCancellableCatching { feedRepository.markAcknowledged(ack.entryIds, clock()) }
    }

    private suspend fun prepareResolvedAction(
        explicitKeyLiteApp: LiteApp?,
        urlFallbackLiteApp: LiteApp?,
        candidateUrl: String,
        destination: BrowserDestination,
        forceIncognito: Boolean,
        sandboxIdOverride: SandboxId?,
    ): ResolvedAction {
        val finalUrl = applyTrackingProtectionIfEnabled(candidateUrl)
        val existingCustomProfileIds = loadExistingCustomProfileIdsBestEffort()

        val resolved: ResolvedTarget = when {
            forceIncognito -> {
                ResolvedTarget(
                    sandboxId = SandboxId.BuiltIn(Sandbox.INCOGNITO),
                    liteApp = null,
                    launchedExplicitlyByKey = false,
                )
            }

            sandboxIdOverride != null -> {
                val targetId = resolveExistingSandboxId(sandboxIdOverride, existingCustomProfileIds)
                val attachedApp = findLiteAppMatchingTargetSandbox(
                    explicitKeyLiteApp = explicitKeyLiteApp,
                    finalUrl = finalUrl,
                    targetSandboxId = targetId,
                    existingCustomProfileIds = existingCustomProfileIds,
                )
                ResolvedTarget(
                    sandboxId = targetId,
                    liteApp = attachedApp,
                    launchedExplicitlyByKey = explicitKeyLiteApp != null && attachedApp?.key == explicitKeyLiteApp.key,
                )
            }

            explicitKeyLiteApp != null -> {
                val targetId = resolveExistingSandboxId(
                    SandboxId.parseOrDefault(explicitKeyLiteApp.sandbox),
                    existingCustomProfileIds,
                )
                ResolvedTarget(
                    sandboxId = targetId,
                    liteApp = explicitKeyLiteApp,
                    launchedExplicitlyByKey = true,
                )
            }

            else -> {
                val containmentMatch = if (isHttpOrHttps(finalUrl)) {
                    resolveDomainContainmentOwner(finalUrl)
                } else {
                    null
                }
                if (containmentMatch != null) {
                    val targetId = resolveExistingSandboxId(
                        containmentMatch.ownerSandboxId,
                        existingCustomProfileIds,
                    )
                    val attachedApp = findLiteAppMatchingTargetSandbox(
                        explicitKeyLiteApp = null,
                        finalUrl = finalUrl,
                        targetSandboxId = targetId,
                        existingCustomProfileIds = existingCustomProfileIds,
                    )
                    ResolvedTarget(
                        sandboxId = targetId,
                        liteApp = attachedApp,
                        launchedExplicitlyByKey = false,
                    )
                } else {
                    val matchedLiteApp = urlFallbackLiteApp ?: if (isHttpOrHttps(finalUrl)) {
                        LiteAppHostMatcher.findBestMatch(
                            targetUrl = finalUrl,
                            liteApps = liteAppRepository.getAllLiteApps(),
                            effectiveTldPlusOne = effectiveTldPlusOneFn,
                        )
                    } else {
                        null
                    }
                    if (matchedLiteApp != null) {
                        val targetId = resolveExistingSandboxId(
                            SandboxId.parseOrDefault(matchedLiteApp.sandbox),
                            existingCustomProfileIds,
                        )
                        ResolvedTarget(
                            sandboxId = targetId,
                            liteApp = matchedLiteApp,
                            launchedExplicitlyByKey = false,
                        )
                    } else {
                        ResolvedTarget(
                            sandboxId = SandboxId.BuiltIn(Sandbox.INCOGNITO),
                            liteApp = null,
                            launchedExplicitlyByKey = false,
                        )
                    }
                }
            }
        }

        return routeResolved(
            targetSandboxId = resolved.sandboxId,
            liteApp = resolved.liteApp,
            finalUrl = finalUrl,
            destination = destination,
            launchedExplicitlyByKey = resolved.launchedExplicitlyByKey,
        )
    }

    private suspend fun findLiteAppMatchingTargetSandbox(
        explicitKeyLiteApp: LiteApp?,
        finalUrl: String,
        targetSandboxId: SandboxId,
        existingCustomProfileIds: Set<String>?,
    ): LiteApp? {
        if (explicitKeyLiteApp != null) {
            val explicitSandbox = resolveExistingSandboxId(
                SandboxId.parseOrDefault(explicitKeyLiteApp.sandbox),
                existingCustomProfileIds,
            )
            if (explicitSandbox == targetSandboxId) {
                return explicitKeyLiteApp
            }
        }
        if (!isHttpOrHttps(finalUrl)) return null
        val bestMatch = LiteAppHostMatcher.findBestMatch(
            targetUrl = finalUrl,
            liteApps = liteAppRepository.getAllLiteApps(),
            effectiveTldPlusOne = effectiveTldPlusOneFn,
        ) ?: return null
        val matchedSandbox = resolveExistingSandboxId(
            SandboxId.parseOrDefault(bestMatch.sandbox),
            existingCustomProfileIds,
        )
        return bestMatch.takeIf { matchedSandbox == targetSandboxId }
    }

    private suspend fun loadExistingCustomProfileIdsBestEffort(): Set<String>? {
        val repo = sandboxPolicyRepository ?: return null
        return runCancellableCatching {
            repo.getCustomProfiles().mapTo(HashSet()) { it.profileId }
        }.getOrNull()
    }

    private fun resolveExistingSandboxId(
        candidate: SandboxId,
        existingCustomProfileIds: Set<String>?,
    ): SandboxId = when (candidate) {
        is SandboxId.BuiltIn -> candidate
        is SandboxId.CustomProfile -> {
            if (existingCustomProfileIds != null && candidate.profileId !in existingCustomProfileIds) {
                SandboxId.BuiltIn(Sandbox.DEFAULT)
            } else {
                candidate
            }
        }
    }

    private suspend fun resolveDomainContainmentOwner(finalUrl: String): DomainContainmentMatch? {
        val repo = sandboxPolicyRepository
        if (repo != null) {
            val rules = runCancellableCatching {
                repo.observeAllDomainRules().first()
            }.getOrElse {
                return domainContainmentEvaluatorProvider?.invoke()?.resolveOwnerForUrl(finalUrl)
            }
            return CompiledDomainContainmentIndex(rules).resolveOwner(finalUrl)
        }
        return domainContainmentEvaluatorProvider?.invoke()?.resolveOwnerForUrl(finalUrl)
    }

    private suspend fun applyTrackingProtectionIfEnabled(candidateUrl: String): String {
        if (!isHttpOrHttps(candidateUrl)) return candidateUrl
        if (!prefsRepository.isTrackingProtectionEnabled()) return candidateUrl

        val cleaned = runCancellableCatching {
            cleanUrlFn(candidateUrl)
        }.getOrElse {
            return candidateUrl
        }

        if (cleaned.removedParamCount > 0u) {
            // Non-fatal statistics persistence failure must not block navigation.
            runCancellableCatching {
                prefsRepository.incrementTrackingUrlsRemovedCount(cleaned.removedParamCount.toLong())
            }
        }

        return cleaned.cleanedUrl.takeIf(::isHttpOrHttps) ?: candidateUrl
    }

    private suspend fun routeResolved(
        targetSandboxId: SandboxId,
        liteApp: LiteApp?,
        finalUrl: String,
        destination: BrowserDestination,
        launchedExplicitlyByKey: Boolean,
    ): ResolvedAction {
        val multiProfileFallbackNotice =
            targetSandboxId is SandboxId.CustomProfile && !multiProfileSupportedProvider()
        val effectiveTargetSandboxId = if (multiProfileFallbackNotice) {
            SandboxId.BuiltIn(Sandbox.INCOGNITO)
        } else {
            targetSandboxId
        }
        val targetBuiltInSandbox = when (effectiveTargetSandboxId) {
            is SandboxId.BuiltIn -> effectiveTargetSandboxId.sandbox
            is SandboxId.CustomProfile -> Sandbox.DEFAULT
        }
        val targetClass = SandboxActivityMapper.activityClassFor(targetBuiltInSandbox)
        val effectiveKey = liteApp?.key

        if (effectiveKey != null && destination != BrowserDestination.READER) {
            liteAppRepository.putPendingUrl(
                PendingUrlAction(
                    liteAppKey = effectiveKey,
                    url = finalUrl,
                    navigateToSettings = destination == BrowserDestination.LITE_APP_SETTINGS,
                ),
            )
        }

        if (destination != BrowserDestination.READER &&
            effectiveTargetSandboxId != SandboxId.BuiltIn(Sandbox.INCOGNITO) &&
            effectiveKey != null
        ) {
            val expectedRouteKey = effectiveTargetSandboxId.routeKey
            val matchingTask = appTaskGateway.getAppTasks().firstOrNull { task ->
                val component = task.componentClassName
                if (!SandboxActivityMapper.isBrowserTaskComponent(component)) return@firstOrNull false
                if (component != targetClass.name) return@firstOrNull false
                val taskSandboxKey = SandboxActivityMapper.extractTaskSandboxKey(task.categories)
                val sandboxMatches = if (taskSandboxKey != null) {
                    taskSandboxKey == expectedRouteKey
                } else {
                    effectiveTargetSandboxId is SandboxId.BuiltIn &&
                        effectiveTargetSandboxId.sandbox != Sandbox.INCOGNITO
                }
                if (!sandboxMatches) return@firstOrNull false
                effectiveKey in task.categories
            }
            if (matchingTask != null) {
                matchingTask.moveToFront()
                return ResolvedAction.Reused(
                    outcome = RouteOutcome.ReusedTask(
                        targetClass = targetClass,
                        liteAppKey = effectiveKey,
                        url = finalUrl,
                    ),
                )
            }
        }

        if (targetBuiltInSandbox.colorName != null) {
            // Best-effort launch reaping must never block opening the user's Lite-App.
            runCancellableCatching { beforeSandboxLaunchReapFn(targetBuiltInSandbox) }
        }

        return ResolvedAction.LaunchBrowser(
            targetClass = targetClass,
            url = finalUrl,
            liteAppKey = effectiveKey,
            destination = destination,
            sandboxIdRouteKey = effectiveTargetSandboxId.routeKey,
            multiProfileFallbackNotice = multiProfileFallbackNotice,
            launchedExplicitlyByKey = launchedExplicitlyByKey,
        )
    }

    private fun executeResolvedAction(action: ResolvedAction): RouteOutcome = when (action) {
        ResolvedAction.Reject -> RouteOutcome.Rejected
        ResolvedAction.OpenAdmin -> {
            activityLauncher.startAdminHome()
            RouteOutcome.OpenedAdmin
        }
        is ResolvedAction.Reused -> action.outcome
        is ResolvedAction.LaunchBrowser -> {
            activityLauncher.startBrowserActivity(
                targetClass = action.targetClass,
                url = action.url,
                liteAppKey = action.liteAppKey,
                destination = action.destination,
                sandboxIdRouteKey = action.sandboxIdRouteKey,
                multiProfileFallbackNotice = action.multiProfileFallbackNotice,
                launchedExplicitlyByKey = action.launchedExplicitlyByKey,
            )
            RouteOutcome.LaunchedNewDocument(
                targetClass = action.targetClass,
                liteAppKey = action.liteAppKey,
                url = action.url,
                destination = action.destination,
            )
        }
    }

    private fun normalizeNavigableOrBlankUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.equals(ABOUT_BLANK, ignoreCase = true)) return ABOUT_BLANK
        val hasControlChars = trimmed.any { it.isISOControl() }
        return if (!hasControlChars && ExternalIntentSanitizer.isAllowedHttpRedirectFallback(trimmed)) {
            trimmed
        } else {
            null
        }
    }

    private fun isHttpOrHttps(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    private data class ResolvedTarget(
        val sandboxId: SandboxId,
        val liteApp: LiteApp?,
        val launchedExplicitlyByKey: Boolean,
    )

    private sealed interface ResolvedAction {
        data object Reject : ResolvedAction
        data object OpenAdmin : ResolvedAction
        data class Reused(val outcome: RouteOutcome.ReusedTask) : ResolvedAction
        data class LaunchBrowser(
            val targetClass: Class<out BrowserActivity>,
            val url: String?,
            val liteAppKey: String?,
            val destination: BrowserDestination,
            val sandboxIdRouteKey: String,
            val multiProfileFallbackNotice: Boolean,
            val launchedExplicitlyByKey: Boolean,
        ) : ResolvedAction
    }

    companion object {
        private const val ABOUT_BLANK: String = "about:blank"

        private fun defaultMultiProfileSupported(): Boolean = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        }.getOrDefault(false)

        /** Builds the launcher shortcut target [Intent] pointing explicitly to [WebActivity] for [liteApp]. */
        fun buildShortcutLaunchIntent(context: Context, liteApp: LiteApp): Intent =
            Intent(context, WebActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                val trimmedStartUrl = liteApp.startUrl.trim()
                if (trimmedStartUrl.isNotEmpty()) {
                    data = trimmedStartUrl.toUri()
                }
                putExtra(LaunchIntentExtras.EXTRA_LITE_APP_KEY, liteApp.key)
            }

        /** Launches the Android system share chooser for [text], excluding LiteBox's own [ShareActivity]. */
        fun launchExternalSystemShare(context: Context, text: String): Boolean {
            if (text.isBlank()) return false
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            val chooser = Intent.createChooser(shareIntent, null).apply {
                putExtra(
                    Intent.EXTRA_EXCLUDE_COMPONENTS,
                    arrayOf<Parcelable>(ComponentName(context, ShareActivity::class.java)),
                )
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            return startActivityBestEffort(context, chooser)
        }

        /** Opens HTTP(S) [url] in an external browser, excluding all components belonging to LiteBox. */
        fun launchExternalBrowserExcludingSelf(context: Context, url: String): Boolean {
            val trimmed = url.trim()
            if (!ExternalIntentSanitizer.isAllowedHttpRedirectFallback(trimmed)) return false

            val baseIntent = Intent(Intent.ACTION_VIEW, trimmed.toUri()).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
            }

            val resolvedHandlers = queryBrowserHandlers(context.packageManager, baseIntent)
            val ownPackageName = context.packageName
            val externalHandlers = resolvedHandlers
                .filter { info ->
                    val activityInfo = info.activityInfo
                    activityInfo != null &&
                        activityInfo.exported &&
                        activityInfo.packageName != ownPackageName
                }
                .distinctBy { "${it.activityInfo.packageName}/${it.activityInfo.name}" }

            if (externalHandlers.isEmpty()) {
                return false
            }

            if (externalHandlers.size == 1) {
                val targetInfo = externalHandlers.single().activityInfo
                val directIntent = Intent(baseIntent).apply {
                    component = ComponentName(targetInfo.packageName, targetInfo.name)
                    if (context !is Activity) {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
                return startActivityBestEffort(context, directIntent)
            }

            val excludedComponents = buildSet {
                add(ComponentName(context, WebActivity::class.java))
                add(ComponentName(context, AdminActivity::class.java))
                resolvedHandlers.forEach { info ->
                    val activityInfo = info.activityInfo
                    if (activityInfo != null && activityInfo.packageName == ownPackageName) {
                        add(ComponentName(activityInfo.packageName, activityInfo.name))
                    }
                }
            }.toTypedArray<Parcelable>()

            val chooser = Intent.createChooser(baseIntent, null).apply {
                putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, excludedComponents)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            return startActivityBestEffort(context, chooser)
        }

        private fun queryBrowserHandlers(
            packageManager: PackageManager,
            intent: Intent,
        ): List<ResolveInfo> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.queryIntentActivities(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }

        private fun startActivityBestEffort(context: Context, intent: Intent): Boolean =
            try {
                startActivityWithNewTaskFallback(context, intent)
                true
            } catch (_: ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            } catch (_: RuntimeException) {
                false
            }
    }
}
