package ai.id.vasperalabs.litebox.core.webview

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.view.View
import android.webkit.GeolocationPermissions
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import ai.id.vasperalabs.litebox.core.model.PermissionCategory
import ai.id.vasperalabs.litebox.core.model.PermissionState
import ai.id.vasperalabs.litebox.core.model.Permissions

/** `WebChromeClient` enforcing site & OS runtime permissions, scoped file chooser grants, popups, and favicon retention. */
class CoreWebChromeClient(
    private val context: Context,
    private val permissionsProvider: () -> Permissions,
    private val shouldSuppressJsAlertsProvider: () -> Boolean,
    private val runtimePermissionRequester: RuntimePermissionRequester,
    private val callbacks: WebViewHostCallbacks,
    private val currentFaviconProvider: () -> Bitmap?,
    private val onFaviconAccepted: (Bitmap) -> Unit,
) : WebChromeClient() {
    private var pendingFilePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingCameraPayload: FileChooserPayload? = null

    /** Delivers the OS file chooser activity result and revokes temporary camera `FileProvider` grants. */
    fun onActivityResult(resultCode: Int, data: Intent?) {
        val callback = pendingFilePathCallback
        val payload = pendingCameraPayload
        pendingFilePathCallback = null
        pendingCameraPayload = null

        val selectedUris = WebFileChooserHelper.extractSelectedUris(
            resultCode = resultCode,
            data = data,
            pendingCameraUri = payload?.pendingCameraUri,
        )
        callback?.onReceiveValue(selectedUris)
        WebFileChooserHelper.revokeCameraUriPermission(
            context = context,
            pendingCameraUri = payload?.pendingCameraUri,
            grantedPackages = payload?.grantedPackages.orEmpty(),
        )
    }

    /** Cancels any active `<input type="file">` callback and revokes pending camera URI grants. */
    fun cancelPendingFileChooser() {
        val callback = pendingFilePathCallback
        val payload = pendingCameraPayload
        pendingFilePathCallback = null
        pendingCameraPayload = null

        callback?.onReceiveValue(null)
        WebFileChooserHelper.revokeCameraUriPermission(
            context = context,
            pendingCameraUri = payload?.pendingCameraUri,
            grantedPackages = payload?.grantedPackages.orEmpty(),
        )
    }

    override fun onPermissionRequest(request: PermissionRequest?) {
        if (request == null) return
        val resources = request.resources ?: emptyArray()
        if (resources.isEmpty()) {
            request.deny()
            return
        }

        val hasCapture = resources.any {
            it == PermissionRequest.RESOURCE_VIDEO_CAPTURE || it == PermissionRequest.RESOURCE_AUDIO_CAPTURE
        }
        val allDrmOrMidi = resources.all {
            it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID || it == PermissionRequest.RESOURCE_MIDI_SYSEX
        }

        if (!hasCapture && allDrmOrMidi) {
            request.grant(resources)
            return
        }

        if (!hasCapture) {
            request.deny()
            return
        }

        when (permissionsProvider().cameraMic) {
            PermissionState.GRANTED -> grantCaptureWithRuntimePermissions(request, resources)
            PermissionState.DENIED -> {
                callbacks.onPermissionDenied(PermissionCategory.AUDIO_VIDEO)
                request.deny()
            }

            PermissionState.UNKNOWN -> {
                callbacks.onRequestPermission(PermissionCategory.AUDIO_VIDEO, resources) { granted ->
                    if (granted) {
                        grantCaptureWithRuntimePermissions(request, resources)
                    } else {
                        callbacks.onPermissionDenied(PermissionCategory.AUDIO_VIDEO)
                        request.deny()
                    }
                }
            }
        }
    }

    private fun grantCaptureWithRuntimePermissions(
        request: PermissionRequest,
        resources: Array<String>,
    ) {
        val androidPermissions = buildList {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in resources) {
                add(Manifest.permission.CAMERA)
            }
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in resources) {
                add(Manifest.permission.RECORD_AUDIO)
            }
        }
        if (androidPermissions.isEmpty()) {
            request.grant(resources)
            return
        }
        runtimePermissionRequester.requestRuntimePermissions(androidPermissions) { osGranted ->
            if (osGranted) {
                request.grant(resources)
            } else {
                request.deny()
            }
        }
    }

    override fun onGeolocationPermissionsShowPrompt(
        origin: String?,
        callback: GeolocationPermissions.Callback?,
    ) {
        if (origin == null || callback == null) {
            callback?.invoke(origin, false, false)
            return
        }
        when (permissionsProvider().location) {
            PermissionState.GRANTED -> requestLocationRuntimePermission(origin, callback)
            PermissionState.DENIED -> {
                callbacks.onPermissionDenied(PermissionCategory.LOCATION)
                callback.invoke(origin, false, false)
            }

            PermissionState.UNKNOWN -> {
                callbacks.onRequestPermission(PermissionCategory.LOCATION, arrayOf(origin)) { granted ->
                    if (granted) {
                        requestLocationRuntimePermission(origin, callback)
                    } else {
                        callbacks.onPermissionDenied(PermissionCategory.LOCATION)
                        callback.invoke(origin, false, false)
                    }
                }
            }
        }
    }

    private fun requestLocationRuntimePermission(
        origin: String,
        callback: GeolocationPermissions.Callback,
    ) {
        runtimePermissionRequester.requestRuntimePermissions(listOf(Manifest.permission.ACCESS_FINE_LOCATION)) { granted ->
            callback.invoke(origin, granted, granted)
        }
    }

    override fun onShowFileChooser(
        webView: WebView?,
        filePathCallback: ValueCallback<Array<Uri>>?,
        fileChooserParams: FileChooserParams?,
    ): Boolean {
        if (filePathCallback == null) return false
        cancelPendingFileChooser()

        return when (permissionsProvider().files) {
            PermissionState.DENIED -> {
                callbacks.onPermissionDenied(PermissionCategory.FILES)
                false
            }

            PermissionState.GRANTED -> {
                launchFileChooser(filePathCallback, fileChooserParams)
                true
            }

            PermissionState.UNKNOWN -> {
                pendingFilePathCallback = filePathCallback
                callbacks.onRequestPermission(PermissionCategory.FILES, emptyArray()) { granted ->
                    if (pendingFilePathCallback !== filePathCallback) {
                        return@onRequestPermission
                    }
                    if (granted) {
                        launchFileChooser(filePathCallback, fileChooserParams)
                    } else {
                        pendingFilePathCallback = null
                        callbacks.onPermissionDenied(PermissionCategory.FILES)
                        filePathCallback.onReceiveValue(null)
                    }
                }
                true
            }
        }
    }

    private fun launchFileChooser(
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: FileChooserParams?,
    ) {
        pendingFilePathCallback = filePathCallback
        val normalizedMime = WebFileChooserHelper.normalizeAcceptMimeType(fileChooserParams?.acceptTypes)

        if (normalizedMime == "video/*") {
            val payload = WebFileChooserHelper.buildChooserPayload(
                context = context,
                fileChooserParams = fileChooserParams,
                includeCameraCapture = false,
            )
            pendingCameraPayload = payload
            callbacks.onRequestStartActivityForResult(payload.chooserIntent)
            return
        }

        runtimePermissionRequester.requestRuntimePermissions(listOf(Manifest.permission.CAMERA)) { granted ->
            if (pendingFilePathCallback !== filePathCallback) {
                return@requestRuntimePermissions
            }
            val payload = WebFileChooserHelper.buildChooserPayload(
                context = context,
                fileChooserParams = fileChooserParams,
                includeCameraCapture = granted,
            )
            pendingCameraPayload = payload
            callbacks.onRequestStartActivityForResult(payload.chooserIntent)
        }
    }

    override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
        if (view == null || callback == null) {
            callback?.onCustomViewHidden()
            return
        }
        callbacks.onShowFullScreen(view, callback)
    }

    override fun onHideCustomView() {
        callbacks.onHideFullScreen()
    }

    override fun onCreateWindow(
        view: WebView?,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: Message?,
    ): Boolean {
        if (!isUserGesture || resultMsg == null) {
            return false
        }
        return callbacks.onCreatePopupWindow(isUserGesture = true, resultMsg = resultMsg)
    }

    override fun onCloseWindow(window: WebView?) {
        callbacks.onClosePopupWindow()
    }

    override fun onJsAlert(
        view: WebView?,
        url: String?,
        message: String?,
        result: JsResult?,
    ): Boolean {
        if (shouldSuppressJsAlertsProvider()) {
            result?.confirm()
            return true
        }
        return super.onJsAlert(view, url, message, result)
    }

    override fun onProgressChanged(view: WebView?, newProgress: Int) {
        callbacks.onProgressChanged(newProgress)
    }

    override fun onReceivedTitle(view: WebView?, title: String?) {
        callbacks.onTitleChanged(title)
    }

    override fun onReceivedIcon(view: WebView?, icon: Bitmap?) {
        if (WebSettingsConfigurator.shouldReplaceFavicon(currentFaviconProvider(), icon)) {
            val accepted = icon ?: return
            onFaviconAccepted(accepted)
            callbacks.onIconChanged(accepted, null)
        }
    }

    override fun onReceivedTouchIconUrl(view: WebView?, url: String?, precomposed: Boolean) {
        if (!url.isNullOrBlank()) {
            callbacks.onIconChanged(currentFaviconProvider(), url)
        }
    }
}
