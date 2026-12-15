package ai.id.vasperalabs.litebox.feature.browser

import ai.id.vasperalabs.litebox.core.domain.SingleShotAction
import ai.id.vasperalabs.litebox.core.model.PermissionCategory
import ai.id.vasperalabs.litebox.core.model.UserAgentRuleMatcher
import ai.id.vasperalabs.litebox.core.webview.DownloadCompletionEvent
import ai.id.vasperalabs.litebox.core.webview.DownloadRequest
import ai.id.vasperalabs.litebox.core.webview.ExternalIntentSanitizer
import ai.id.vasperalabs.litebox.core.webview.HttpAuthChallenge
import ai.id.vasperalabs.litebox.core.webview.SslCertificateInfo
import ai.id.vasperalabs.litebox.core.webview.SslErrorAction
import ai.id.vasperalabs.litebox.core.webview.SslErrorPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

/**
 * Owns active browser dialogs and fail-closed one-shot security/download handlers backed by
 * [SingleShotAction] across [WebViewTarget.MAIN] and [WebViewTarget.POPUP].
 */
internal class PendingSecurityPromptCoordinator(
    private val isIncognitoProcess: Boolean,
    private val state: MutableStateFlow<BrowserUiState>,
    private val updateState: ((BrowserUiState) -> BrowserUiState) -> Unit,
    private val emitEffect: (BrowserEffect) -> Unit,
    private val onBeforeDialogChange: (replacingWith: BrowserDialogState?) -> Unit,
    private val persistRememberedPermission: (category: PermissionCategory, granted: Boolean) -> Unit,
) {
    private sealed interface HttpAuthDecision {
        data class Proceed(val username: String, val password: String) : HttpAuthDecision
        data object Cancel : HttpAuthDecision
    }

    private data class DownloadConfirmPayload(
        val filename: String,
        val mimeType: String,
    )

    private sealed interface PendingPrompt {
        val target: WebViewTarget
        fun cancelFailClosed()

        class HttpAuth(
            override val target: WebViewTarget,
            val action: SingleShotAction<HttpAuthDecision>,
        ) : PendingPrompt {
            override fun cancelFailClosed() {
                action.invokeOnce(HttpAuthDecision.Cancel)
            }
        }

        class Ssl(
            override val target: WebViewTarget,
            val info: SslCertificateInfo,
            val action: SingleShotAction<SslErrorAction>,
        ) : PendingPrompt {
            override fun cancelFailClosed() {
                action.invokeOnce(SslErrorAction.Cancel)
            }
        }

        class Permission(
            override val target: WebViewTarget,
            val category: PermissionCategory,
            val action: SingleShotAction<Boolean>,
        ) : PendingPrompt {
            override fun cancelFailClosed() {
                action.invokeOnce(false)
            }
        }

        class Download(
            override val target: WebViewTarget,
            val action: SingleShotAction<DownloadConfirmPayload>,
        ) : PendingPrompt {
            override fun cancelFailClosed() = Unit
        }
    }

    private var nextRequestId: Long = 1L
    private val pendingPrompts = LinkedHashMap<Long, PendingPrompt>()

    fun showDialog(dialog: BrowserDialogState) {
        showDialogCancellingReplaced(dialog) {}
    }

    fun dismissActiveDialog() {
        val currentDialog = state.value.activeDialog
        onBeforeDialogChange(null)
        cancelPendingForDialog(currentDialog)
        updateState { it.copy(activeDialog = null) }
    }

    fun onSslError(
        target: WebViewTarget,
        info: SslCertificateInfo,
        respond: (SslErrorAction) -> Unit,
    ) {
        val id = nextRequestId++
        val prompt = PendingPrompt.Ssl(
            target = target,
            info = info,
            action = SingleShotAction(respond),
        )
        val canRemember = !isIncognitoProcess &&
            info.host.isNotBlank() &&
            info.spkiSha256Hex != null &&
            SslErrorPolicy.isValidSpkiSha256Hex(info.spkiSha256Hex)
        val dialog = BrowserDialogState.SslWarning(
            requestId = id,
            info = info,
            canRememberOverride = canRemember,
        )
        showDialogCancellingReplaced(dialog) {
            pendingPrompts[id] = prompt
        }
    }

    fun onHttpAuthRequest(
        target: WebViewTarget,
        challenge: HttpAuthChallenge,
        proceed: (user: String, pass: String) -> Unit,
        cancel: () -> Unit,
    ) {
        val id = nextRequestId++
        val prompt = PendingPrompt.HttpAuth(
            target = target,
            action = SingleShotAction { decision ->
                when (decision) {
                    is HttpAuthDecision.Proceed -> proceed(decision.username, decision.password)
                    HttpAuthDecision.Cancel -> cancel()
                }
            },
        )
        val dialog = BrowserDialogState.HttpAuth(
            requestId = id,
            host = challenge.host,
            realm = challenge.realm,
        )
        showDialogCancellingReplaced(dialog) {
            pendingPrompts[id] = prompt
        }
    }

    fun onRequestPermission(
        target: WebViewTarget,
        category: PermissionCategory,
        resources: Array<String>,
        onDecision: (granted: Boolean) -> Unit,
    ) {
        val id = nextRequestId++
        val prompt = PendingPrompt.Permission(
            target = target,
            category = category,
            action = SingleShotAction(onDecision),
        )
        val current = state.value
        val originOrLabel = resources.firstOrNull { it.isNotBlank() }
            ?: UserAgentRuleMatcher.extractNormalizedHttpHost(current.displayedUrl)
            ?: current.liteAppName
        val dialog = BrowserDialogState.SitePermission(
            requestId = id,
            category = category,
            resources = resources.toList(),
            originOrLabel = originOrLabel,
            canRememberForLiteApp = current.canPersistSettings,
        )
        showDialogCancellingReplaced(dialog) {
            pendingPrompts[id] = prompt
        }
    }

    fun onPermissionDenied(category: PermissionCategory) {
        val toastKey = when (category) {
            PermissionCategory.LOCATION -> BrowserToastKey.PERMISSION_DENIED_LOCATION
            PermissionCategory.FILES -> BrowserToastKey.PERMISSION_DENIED_FILES
            PermissionCategory.AUDIO_VIDEO -> BrowserToastKey.PERMISSION_DENIED_AUDIO_VIDEO
        }
        emitEffect(BrowserEffect.ShowToastMessageRes(toastKey))
    }

    fun onDownloadRequested(
        target: WebViewTarget,
        request: DownloadRequest,
        confirmHttpDownload: (filename: String, mimeType: String) -> Unit,
    ) {
        val id = nextRequestId++
        val prompt = PendingPrompt.Download(
            target = target,
            action = SingleShotAction { payload ->
                confirmHttpDownload(payload.filename, payload.mimeType)
            },
        )
        val dialog = BrowserDialogState.DownloadConfirm(requestId = id, request = request)
        showDialogCancellingReplaced(dialog) {
            pendingPrompts[id] = prompt
        }
    }

    fun onDownloadCompleted(event: DownloadCompletionEvent) {
        val contentUri = event.contentUriString?.trim()?.takeIf { it.isNotEmpty() }
        if (event.success && event.isEphemeralIncognito && contentUri != null) {
            showDialog(
                BrowserDialogState.IncognitoDownloadReady(
                    filename = event.filename,
                    mimeType = event.mimeType,
                    contentUriString = contentUri,
                ),
            )
            return
        }
        val key = if (event.success) {
            BrowserToastKey.DOWNLOAD_COMPLETED
        } else {
            BrowserToastKey.DOWNLOAD_FAILED
        }
        emitEffect(BrowserEffect.ShowToastMessageRes(key, event.filename.takeIf { it.isNotBlank() }))
    }

    fun handleSubmitHttpAuth(requestId: Long, username: String, password: String) {
        val prompt = takeTypedPrompt<PendingPrompt.HttpAuth>(requestId) ?: return
        dismissMatchingDialog(requestId)
        prompt.action.invokeOnce(HttpAuthDecision.Proceed(username, password))
    }

    fun handleCancelHttpAuth(requestId: Long) {
        val prompt = takeTypedPrompt<PendingPrompt.HttpAuth>(requestId) ?: return
        dismissMatchingDialog(requestId)
        prompt.action.invokeOnce(HttpAuthDecision.Cancel)
    }

    fun handleSubmitSslDecision(requestId: Long, remember: Boolean, ttlSeconds: Long) {
        val prompt = takeTypedPrompt<PendingPrompt.Ssl>(requestId) ?: return
        dismissMatchingDialog(requestId)

        if (!remember) {
            prompt.action.invokeOnce(SslErrorAction.ProceedOnce(prompt.info.host))
            return
        }

        val spki = prompt.info.spkiSha256Hex?.trim()?.lowercase(Locale.ROOT)
        val validTtl = ttlSeconds in BrowserDialogState.SslWarning.ALLOWED_TTL_SECONDS &&
            SslErrorPolicy.validateTtlSeconds(ttlSeconds) != null
        if (isIncognitoProcess ||
            prompt.info.host.isBlank() ||
            spki == null ||
            !SslErrorPolicy.isValidSpkiSha256Hex(spki) ||
            !validTtl
        ) {
            // Fail closed on invalid TTLs, missing SPKI, or Incognito attempts.
            prompt.action.invokeOnce(SslErrorAction.Cancel)
            return
        }

        prompt.action.invokeOnce(
            SslErrorAction.ProceedAndRemember(
                host = prompt.info.host,
                spkiSha256Hex = spki,
                ttlSeconds = ttlSeconds,
            ),
        )
    }

    fun handleCancelSslWarning(requestId: Long) {
        val prompt = takeTypedPrompt<PendingPrompt.Ssl>(requestId) ?: return
        dismissMatchingDialog(requestId)
        prompt.action.invokeOnce(SslErrorAction.Cancel)
    }

    fun handleRespondSitePermission(requestId: Long, granted: Boolean, remember: Boolean) {
        val prompt = takeTypedPrompt<PendingPrompt.Permission>(requestId) ?: return
        dismissMatchingDialog(requestId)
        prompt.action.invokeOnce(granted)

        if (remember) {
            persistRememberedPermission(prompt.category, granted)
        }
    }

    fun handleConfirmDownload(requestId: Long, filename: String, mimeType: String) {
        val prompt = takeTypedPrompt<PendingPrompt.Download>(requestId) ?: return
        dismissMatchingDialog(requestId)
        val trimmedFilename = filename.trim()
        val trimmedMime = mimeType.trim()
        if (trimmedFilename.isEmpty() || trimmedMime.isEmpty()) return
        prompt.action.invokeOnce(DownloadConfirmPayload(trimmedFilename, trimmedMime))
    }

    fun handleOpenDownloadExternal(requestId: Long, url: String) {
        if (pendingPrompts[requestId] is PendingPrompt.Download) {
            pendingPrompts.remove(requestId)
        }
        dismissMatchingDialog(requestId)
        if (ExternalIntentSanitizer.isAllowedHttpRedirectFallback(url)) {
            emitEffect(BrowserEffect.OpenExternalBrowser(url))
        }
    }

    fun handleCancelDownload(requestId: Long) {
        if (pendingPrompts[requestId] is PendingPrompt.Download) {
            pendingPrompts.remove(requestId)
        }
        dismissMatchingDialog(requestId)
    }

    fun handleOpenIncognitoDownload(contentUriString: String, mimeType: String) {
        if (contentUriString.isBlank()) return
        emitEffect(
            BrowserEffect.OpenContentUri(
                contentUriString = contentUriString,
                mimeType = mimeType,
            ),
        )
    }

    fun handleShareIncognitoDownload(
        contentUriString: String,
        mimeType: String,
        filename: String,
    ) {
        if (contentUriString.isBlank()) return
        emitEffect(
            BrowserEffect.ShareContentUri(
                contentUriString = contentUriString,
                mimeType = mimeType,
                filename = filename,
            ),
        )
    }

    fun cancelPendingForTarget(target: WebViewTarget) {
        val activeRequestId = state.value.activeDialog?.requestIdOrNull()
        var clearedActive = false
        val iter = pendingPrompts.entries.iterator()
        while (iter.hasNext()) {
            val (id, prompt) = iter.next()
            if (prompt.target == target) {
                iter.remove()
                prompt.cancelFailClosed()
                if (id == activeRequestId) clearedActive = true
            }
        }
        if (clearedActive) {
            updateState { it.copy(activeDialog = null) }
        }
    }

    fun cancelAllPendingPrompts() {
        val snapshot = pendingPrompts.values.toList()
        pendingPrompts.clear()
        snapshot.forEach { it.cancelFailClosed() }
    }

    private inline fun <reified P : PendingPrompt> takeTypedPrompt(requestId: Long): P? {
        val existing = pendingPrompts[requestId] as? P ?: return null
        pendingPrompts.remove(requestId)
        return existing
    }

    private inline fun showDialogCancellingReplaced(
        dialog: BrowserDialogState,
        registerNewPrompt: () -> Unit,
    ) {
        onBeforeDialogChange(dialog)
        cancelPendingForDialog(state.value.activeDialog)
        registerNewPrompt()
        updateState { it.copy(activeDialog = dialog) }
    }

    private fun cancelPendingForDialog(dialog: BrowserDialogState?) {
        val requestId = dialog?.requestIdOrNull() ?: return
        pendingPrompts.remove(requestId)?.cancelFailClosed()
    }

    private fun dismissMatchingDialog(requestId: Long) {
        state.update { current ->
            val active = current.activeDialog
            if (active != null && active.requestIdOrNull() == requestId) {
                current.copy(activeDialog = null)
            } else {
                current
            }
        }
    }

    private fun BrowserDialogState.requestIdOrNull(): Long? = when (this) {
        is BrowserDialogState.HttpAuth -> requestId
        is BrowserDialogState.SslWarning -> requestId
        is BrowserDialogState.SitePermission -> requestId
        is BrowserDialogState.DownloadConfirm -> requestId
        else -> null
    }
}
