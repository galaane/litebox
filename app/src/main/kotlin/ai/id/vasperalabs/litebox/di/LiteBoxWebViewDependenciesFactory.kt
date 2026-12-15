package ai.id.vasperalabs.litebox.di

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import ai.id.vasperalabs.litebox.R
import ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.database.SslOverrideRepositoryStore
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.model.CompiledDomainContainmentIndex
import ai.id.vasperalabs.litebox.core.model.CompiledDomainUserAgentIndex
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DomainContainmentMatch
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRule
import ai.id.vasperalabs.litebox.core.model.EffectiveUserAgent
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxDomainRule
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.core.network.OAuthHostsMatcher
import ai.id.vasperalabs.litebox.core.prefs.PrefsKeys
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.core.webview.ActiveDownloadLeaseRegistry
import ai.id.vasperalabs.litebox.core.webview.ContentBlockerEvaluator
import ai.id.vasperalabs.litebox.core.webview.DomainContainmentPolicyEvaluator
import ai.id.vasperalabs.litebox.core.webview.DomainUserAgentPolicyEvaluator
import ai.id.vasperalabs.litebox.core.webview.EphemeralHttpDownloader
import ai.id.vasperalabs.litebox.core.webview.ExternalIntentLauncher
import ai.id.vasperalabs.litebox.core.webview.ExternalIntentSanitizer
import ai.id.vasperalabs.litebox.core.webview.InMemorySslOverrideRepository
import ai.id.vasperalabs.litebox.core.webview.NoOpActiveDownloadLeaseRegistry
import ai.id.vasperalabs.litebox.core.webview.NoOpProxyGateProvider
import ai.id.vasperalabs.litebox.core.webview.OAuthAllowlistEvaluator
import ai.id.vasperalabs.litebox.core.webview.PageMetadataFetcher
import ai.id.vasperalabs.litebox.core.webview.ProxyGateProvider
import ai.id.vasperalabs.litebox.core.webview.RuntimePermissionRequester
import ai.id.vasperalabs.litebox.core.webview.SslOverrideRepository
import ai.id.vasperalabs.litebox.core.webview.TrackingUrlCleaner
import ai.id.vasperalabs.litebox.core.webview.WebDownloadPreferenceProvider
import ai.id.vasperalabs.litebox.core.webview.WebNotificationHelper
import ai.id.vasperalabs.litebox.core.webview.WebViewDependencies
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import uniffi.litebox_core.CleanedUrlResult
import java.io.IOException
import java.util.Objects

/** Builds process-, container-, and Incognito-isolated [WebViewDependencies] for `:core:webview` hosts. */
class LiteBoxWebViewDependenciesFactory(
    private val processSandbox: Sandbox,
    private val contentBlockerHydrator: ContentBlockerHydrator,
    private val prefsRepository: PrefsRepository,
    private val sslOverrideRepositoryStore: SslOverrideRepositoryStore,
    private val oAuthHostsMatcher: OAuthHostsMatcher,
    private val httpFetcher: HttpFetcher,
    private val scope: CoroutineScope,
    private val notificationHelper: WebNotificationHelper,
    private val externalIntentLauncher: ExternalIntentLauncher,
    private val chromeMajorVersionProvider: () -> String,
    private val isHostBlockedFn: (host: String?, checkEtld: Boolean) -> Boolean,
    private val isUrlBlockedFn: (url: String, checkEtld: Boolean) -> Boolean,
    private val effectiveTldPlusOneFn: (host: String) -> String?,
    private val cleanUrlFn: (String) -> CleanedUrlResult = RustCoreBridge::cleanUrl,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val ephemeralHttpDownloader: EphemeralHttpDownloader? = null,
    private val domainUserAgentRuleRepository: DomainUserAgentRuleRepository? = null,
    private val sandboxPolicyRepository: SandboxPolicyRepository? = null,
    private val ensureMigratedFn: (suspend () -> Unit)? = null,
    private val proxyGateProvider: ProxyGateProvider = NoOpProxyGateProvider,
    private val activeDownloadLeases: ActiveDownloadLeaseRegistry = NoOpActiveDownloadLeaseRegistry,
    private val awaitStartupSslCleanupFn: (suspend () -> Unit)? = null,
) {
    /** Convenience constructor wiring Android platform helpers, v2 repositories, and Rust FFI from [appContainer]. */
    constructor(appContainer: LiteBoxAppContainer) : this(
        processSandbox = appContainer.processSandbox,
        contentBlockerHydrator = appContainer.contentBlockerHydrator,
        prefsRepository = appContainer.prefsRepository,
        sslOverrideRepositoryStore = appContainer.sslOverrideRepositoryStore,
        oAuthHostsMatcher = appContainer.oAuthHostsMatcher,
        httpFetcher = appContainer.httpFetcher,
        scope = appContainer.containerScope,
        notificationHelper = AndroidWebNotificationHelper(appContainer.appContext),
        externalIntentLauncher = AndroidExternalIntentLauncher(appContainer.appContext),
        chromeMajorVersionProvider = appContainer::resolveChromeMajorVersion,
        isHostBlockedFn = { host, checkEtld ->
            RustCoreBridge.isRequestHostBlocked(appContainer.appContext, host, checkEtld)
        },
        isUrlBlockedFn = { url, checkEtld ->
            RustCoreBridge.isUrlBlocked(appContainer.appContext, url, checkEtld)
        },
        effectiveTldPlusOneFn = { host ->
            RustCoreBridge.effectiveTldPlusOne(appContainer.appContext, host)
        },
        cleanUrlFn = RustCoreBridge::cleanUrl,
        ephemeralHttpDownloader = appContainer.okHttpEphemeralHttpDownloader,
        domainUserAgentRuleRepository = appContainer.domainUserAgentRuleRepository,
        sandboxPolicyRepository = appContainer.sandboxPolicyRepository,
        ensureMigratedFn = { appContainer.storageV2Migrator.migrateIfNeeded() },
        proxyGateProvider = appContainer.sandboxProxyController,
        activeDownloadLeases = appContainer.sandboxActiveDownloadTracker.registryFor(appContainer.processSandbox),
        awaitStartupSslCleanupFn = appContainer::awaitStartupEphemeralSslCleanup,
    )

    @Volatile
    private var trackingEnabled: Boolean = false

    @Volatile
    private var searchTemplate: String = PrefsKeys.DEFAULT_SEARCH_QUERY_URL

    @Volatile
    private var compiledUaIndex: CompiledDomainUserAgentIndex = CompiledDomainUserAgentIndex(emptyList())

    @Volatile
    private var lastUaRules: List<DomainUserAgentRule>? = null

    @Volatile
    private var compiledContainmentIndex: CompiledDomainContainmentIndex = CompiledDomainContainmentIndex(emptyList())

    @Volatile
    private var lastContainmentRules: List<SandboxDomainRule>? = null

    private val indexUpdateLock = Any()

    @Volatile
    private var oauthUaCompatEnabled: Boolean = true

    private val initialHydrationDone = CompletableDeferred<Unit>()

    init {
        scope.launch(ioDispatcher) {
            try {
                refreshTrackingEnabled()
            } finally {
                initialHydrationDone.complete(Unit)
            }
            launch {
                collectSafely(prefsRepository.observeTrackingProtectionEnabled()) { enabled ->
                    trackingEnabled = enabled
                }
            }
            launch {
                collectSafely(prefsRepository.observeSearchQueryUrl()) { template ->
                    searchTemplate = template
                }
            }
            launch {
                collectSafely(prefsRepository.observeOAuthUaCompatEnabled()) { enabled ->
                    oauthUaCompatEnabled = enabled
                }
            }
            if (domainUserAgentRuleRepository != null) {
                launch {
                    collectSafely(domainUserAgentRuleRepository.observeAllRules()) { rules ->
                        updateUaRulesIfChanged(rules)
                    }
                }
            }
            if (sandboxPolicyRepository != null) {
                launch {
                    collectSafely(sandboxPolicyRepository.observeAllDomainRules()) { rules ->
                        updateContainmentRulesIfChanged(rules)
                    }
                }
            }
        }
    }

    /** Suspends up to [timeoutMs] until initial repository hydration has populated cached dependencies. */
    suspend fun awaitInitialHydration(timeoutMs: Long = DEFAULT_HYDRATION_TIMEOUT_MS) {
        if (initialHydrationDone.isCompleted) return
        val boundedTimeoutMs = timeoutMs.coerceAtLeast(0L)
        if (boundedTimeoutMs == 0L) return
        withTimeoutOrNull(boundedTimeoutMs) {
            initialHydrationDone.await()
        }
    }

    private suspend fun runMigrationSafely() {
        try {
            ensureMigratedFn?.invoke()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Non-fatal migration error; retry occurs on subsequent reads.
        }
    }

    private suspend fun <T> collectSafely(flow: Flow<T>, onValue: (T) -> Unit) {
        try {
            flow.collect { value ->
                onValue(value)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Fallback to explicit refreshTrackingEnabled() calls on lifecycle resume.
        }
    }

    private val contentBlockerEvaluator = object : ContentBlockerEvaluator {
        override fun isHydrated(): Boolean = contentBlockerHydrator.isHydrated()

        override suspend fun ensureHydratedForSubresource(timeoutMs: Long) {
            contentBlockerHydrator.awaitHydrated(timeoutMs)
        }

        override fun ensureHydratedForSubresourceBlocking(timeoutMs: Long) {
            if (!contentBlockerHydrator.isHydrated()) {
                contentBlockerHydrator.awaitHydratedBlocking(timeoutMs)
            }
        }

        override fun isHostBlocked(host: String?, checkEtld: Boolean): Boolean =
            isHostBlockedFn(host, checkEtld)

        override fun isUrlBlocked(url: String, checkEtld: Boolean): Boolean =
            isUrlBlockedFn(url, checkEtld)

        override fun effectiveTldPlusOne(host: String): String? =
            effectiveTldPlusOneFn(host)
    }

    private val trackingCleaner = object : TrackingUrlCleaner {
        override fun isEnabled(): Boolean = trackingEnabled

        override suspend fun refreshEnabled() {
            refreshTrackingEnabled()
        }

        override fun cleanUrl(rawUrl: String): CleanedUrlResult = cleanUrlFn(rawUrl)

        override fun onTrackingParamsRemoved(removedCount: Int) {
            if (removedCount <= 0) return
            scope.launch(ioDispatcher) {
                try {
                    prefsRepository.incrementTrackingUrlsRemovedCount(removedCount.toLong())
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Non-fatal counter persistence failure must not interrupt browsing.
                }
            }
        }
    }

    private val oAuthAllowlist = object : OAuthAllowlistEvaluator {
        override suspend fun warmUp() {
            oAuthHostsMatcher.warmUp()
        }

        override fun isOAuthUrlImmediate(url: String): Boolean =
            oAuthHostsMatcher.isOAuthUrlCached(url)

        override fun isOAuthHostImmediate(normalizedHost: String, fallbackUrl: String): Boolean =
            oAuthHostsMatcher.isOAuthHostCached(normalizedHost)
    }

    private val pageMetadataFetcher = object : PageMetadataFetcher {
        override suspend fun fetchManifestJson(url: String, maxBytes: Long): Result<String> {
            val trimmed = url.trim()
            val httpUrl = trimmed.toHttpUrlOrNull()
                ?: return Result.failure(IllegalArgumentException("Invalid manifest URL"))
            if (!httpUrl.isHttps && httpUrl.host !in LOOPBACK_HOSTS) {
                return Result.failure(IllegalArgumentException("Manifest URL must use HTTPS or loopback HTTP"))
            }
            return httpFetcher.fetchBytes(
                url = trimmed,
                forceNetwork = false,
                maxBytes = maxBytes,
            ).mapCatching { response ->
                if (response.statusCode !in 200..299) {
                    throw IOException("HTTP ${response.statusCode} fetching manifest")
                }
                response.bodyBytes.toString(Charsets.UTF_8)
            }
        }
    }

    private val downloadPreferences = object : WebDownloadPreferenceProvider {
        override suspend fun isOpenAfterDownloading(): Boolean =
            prefsRepository.isOpenAfterDownloading()
    }

    private val domainUserAgentPolicy = object : DomainUserAgentPolicyEvaluator {
        override fun resolveForUrl(url: String?, baseSettings: CoreWebViewSettings): EffectiveUserAgent =
            compiledUaIndex.resolveWithHostOAuth(
                url = url,
                baseSettings = baseSettings,
                oauthCompatEnabled = oauthUaCompatEnabled,
                isOAuthHost = oAuthAllowlist::isOAuthHostImmediate,
            )
    }

    private val domainContainmentPolicy = object : DomainContainmentPolicyEvaluator {
        override fun resolveOwnerForUrl(url: String?): DomainContainmentMatch? =
            compiledContainmentIndex.resolveOwner(url)

        override fun resolveOwnerForHost(normalizedHost: String, fallbackUrl: String): DomainContainmentMatch? =
            compiledContainmentIndex.resolveOwnerForNormalizedHost(normalizedHost)
    }

    /** Returns the process-cached reactive [DomainContainmentPolicyEvaluator] snapshot. */
    fun domainContainmentPolicySnapshot(): DomainContainmentPolicyEvaluator = domainContainmentPolicy

    /** Creates [WebViewDependencies], strictly isolating TLS overrides in memory whenever [incognito] or `:incognito` is active. */
    fun create(incognito: Boolean = false): WebViewDependencies =
        create(
            incognito = incognito,
            runtimePermissionRequester = DefaultRuntimePermissionRequester,
        )

    /** Creates [WebViewDependencies] with an explicit host [runtimePermissionRequester]. */
    fun create(
        incognito: Boolean,
        runtimePermissionRequester: RuntimePermissionRequester,
    ): WebViewDependencies = createForSandbox(
        sandboxId = SandboxId.BuiltIn(if (incognito) Sandbox.INCOGNITO else processSandbox),
        incognito = incognito,
        isEphemeralContainer = incognito || processSandbox == Sandbox.INCOGNITO,
        runtimePermissionRequester = runtimePermissionRequester,
    )

    /**
     * Creates [WebViewDependencies] scoped to [sandboxId], wiring per-container TLS overrides,
     * ephemeral downloader, compiled UA/containment evaluators, and fail-closed proxy gate.
     */
    fun createForSandbox(
        sandboxId: SandboxId,
        incognito: Boolean = (sandboxId == SandboxId.BuiltIn(Sandbox.INCOGNITO)),
        isEphemeralContainer: Boolean = incognito,
        runtimePermissionRequester: RuntimePermissionRequester = DefaultRuntimePermissionRequester,
    ): WebViewDependencies {
        val effectiveSandboxId = if (incognito) SandboxId.BuiltIn(Sandbox.INCOGNITO) else sandboxId
        val isIncognitoMode = incognito ||
            processSandbox == Sandbox.INCOGNITO ||
            effectiveSandboxId == SandboxId.BuiltIn(Sandbox.INCOGNITO)
        val useEphemeralDownloader = isIncognitoMode || isEphemeralContainer
        val sslRepo: SslOverrideRepository = if (isIncognitoMode) {
            InMemorySslOverrideRepository()
        } else {
            PersistentV2SslOverrideRepository(
                store = sslOverrideRepositoryStore,
                sandboxId = effectiveSandboxId,
                ensureMigratedFn = ensureMigratedFn,
                awaitStartupSslCleanupFn = awaitStartupSslCleanupFn,
            )
        }
        return WebViewDependencies(
            contentBlocker = contentBlockerEvaluator,
            trackingCleaner = trackingCleaner,
            sslOverrides = sslRepo,
            oAuthAllowlist = oAuthAllowlist,
            pageMetadataFetcher = pageMetadataFetcher,
            downloadPreferences = downloadPreferences,
            notificationHelper = notificationHelper,
            runtimePermissionRequester = runtimePermissionRequester,
            externalIntentLauncher = externalIntentLauncher,
            chromeMajorVersionProvider = chromeMajorVersionProvider,
            searchTemplateProvider = { searchTemplate },
            domainUserAgentPolicy = domainUserAgentPolicy,
            ephemeralHttpDownloader = if (useEphemeralDownloader || processSandbox != Sandbox.DEFAULT) {
                ephemeralHttpDownloader
            } else {
                null
            },
            domainContainmentPolicy = domainContainmentPolicy,
            proxyGate = proxyGateProvider,
            activeDownloadLeases = activeDownloadLeases,
        )
    }

    /** Synchronously refreshes cached tracking-protection, search-template, UA-policy, and containment state. */
    suspend fun refreshTrackingEnabled() {
        runCancellableCatching { prefsRepository.isTrackingProtectionEnabled() }
            .onSuccess { trackingEnabled = it }
        runCancellableCatching { prefsRepository.getSearchQueryUrl() }
            .onSuccess { searchTemplate = it }
        runCancellableCatching { prefsRepository.isOAuthUaCompatEnabled() }
            .onSuccess { oauthUaCompatEnabled = it }
        if (domainUserAgentRuleRepository != null || sandboxPolicyRepository != null) {
            runMigrationSafely()
        }
        if (domainUserAgentRuleRepository != null) {
            runCancellableCatching { domainUserAgentRuleRepository.getAllRules() }
                .onSuccess { updateUaRulesIfChanged(it) }
        }
        if (sandboxPolicyRepository != null) {
            runCancellableCatching { sandboxPolicyRepository.getAllDomainRules() }
                .onSuccess { updateContainmentRulesIfChanged(it) }
        }
    }

    private fun updateUaRulesIfChanged(rules: List<DomainUserAgentRule>) {
        if (lastUaRules == rules) return
        synchronized(indexUpdateLock) {
            if (lastUaRules == rules) return
            compiledUaIndex = CompiledDomainUserAgentIndex(rules)
            lastUaRules = rules
        }
    }

    private fun updateContainmentRulesIfChanged(rules: List<SandboxDomainRule>) {
        if (lastContainmentRules == rules) return
        synchronized(indexUpdateLock) {
            if (lastContainmentRules == rules) return
            compiledContainmentIndex = CompiledDomainContainmentIndex(rules)
            lastContainmentRules = rules
        }
    }

    private class PersistentV2SslOverrideRepository(
        private val store: SslOverrideRepositoryStore,
        private val sandboxId: SandboxId,
        private val ensureMigratedFn: (suspend () -> Unit)?,
        private val awaitStartupSslCleanupFn: (suspend () -> Unit)?,
    ) : SslOverrideRepository {
        private suspend fun awaitStartupAndMigration() {
            try {
                awaitStartupSslCleanupFn?.invoke()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort startup cleanup barrier before v2 SSL access.
            }
            try {
                ensureMigratedFn?.invoke()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort migration before v2 SSL access.
            }
        }

        override suspend fun isAllowed(host: String, spkiSha256Hex: String, nowMs: Long): Boolean {
            awaitStartupAndMigration()
            return store.isAllowed(
                host = host,
                spkiSha256 = spkiSha256Hex,
                nowMs = nowMs,
                sandboxId = sandboxId,
            )
        }

        override suspend fun grantOverride(
            host: String,
            spkiSha256Hex: String,
            ttlSeconds: Long,
            nowMs: Long,
        ) {
            awaitStartupAndMigration()
            store.grantOverride(
                host = host,
                spkiSha256 = spkiSha256Hex,
                ttlSeconds = ttlSeconds,
                nowMs = nowMs,
                sandboxId = sandboxId,
            )
        }

        override suspend fun clearForSandbox(sandboxId: SandboxId) {
            awaitStartupAndMigration()
            store.clearForSandbox(sandboxId)
        }
    }

    private object DefaultRuntimePermissionRequester : RuntimePermissionRequester

    private class AndroidExternalIntentLauncher(
        context: Context,
    ) : ExternalIntentLauncher {
        private val appContext: Context = context.applicationContext ?: context

        override fun launchNonHttpUri(rawUri: String): Boolean =
            ExternalIntentSanitizer.launchNonHttpUri(appContext, rawUri)

        override fun launchExternalHttpUrl(url: String): Boolean =
            ExternalIntentSanitizer.launchExternalHttpUrl(appContext, url)
    }

    private class AndroidWebNotificationHelper(
        context: Context,
    ) : WebNotificationHelper {
        private val appContext: Context = context.applicationContext ?: context

        override fun notifyBlobSaved(
            filename: String,
            mimeType: String,
            contentUri: Uri,
            autoOpenIntent: Intent?,
        ) {
            if (!canPostNotifications()) return

            val notificationManager = NotificationManagerCompat.from(appContext)
            ensureChannel(notificationManager)

            val safeName = filename.trim().ifEmpty {
                contentUri.lastPathSegment ?: appContext.getString(R.string.unknown)
            }
            val notificationId = Objects.hash(BLOB_CHANNEL_ID, contentUri.toString(), safeName)

            val builder = NotificationCompat.Builder(appContext, BLOB_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_litebox)
                .setContentTitle(appContext.getString(R.string.blob_download_complete_title))
                .setContentText(appContext.getString(R.string.blob_download_saved_text, safeName))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)

            if (autoOpenIntent != null) {
                val sanitizedIntent = Intent(autoOpenIntent).apply {
                    component = null
                    selector = null
                    identifier = contentUri.toString()
                }
                val contentPendingIntent = PendingIntent.getActivity(
                    appContext,
                    notificationId,
                    sanitizedIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                builder.setContentIntent(contentPendingIntent)
            }

            notifySafely(notificationManager, BLOB_CHANNEL_ID, notificationId, builder.build())
        }

        private fun canPostNotifications(): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) return false
            }
            return NotificationManagerCompat.from(appContext).areNotificationsEnabled()
        }

        private fun ensureChannel(notificationManager: NotificationManagerCompat) {
            val channel = NotificationChannel(
                BLOB_CHANNEL_ID,
                appContext.getString(R.string.blob_download_channel_name),
                NotificationManager.IMPORTANCE_HIGH,
            )
            notificationManager.createNotificationChannel(channel)
        }

        @SuppressLint("MissingPermission")
        private fun notifySafely(
            notificationManager: NotificationManagerCompat,
            tag: String,
            id: Int,
            notification: Notification,
        ) {
            try {
                notificationManager.notify(tag, id, notification)
            } catch (_: SecurityException) {
                // Permission may be revoked concurrently between canPostNotifications() and notify().
            }
        }
    }

    private companion object {
        const val BLOB_CHANNEL_ID = "BlobDownloader"
        const val DEFAULT_HYDRATION_TIMEOUT_MS = 2_000L
        val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "::1")
    }
}
