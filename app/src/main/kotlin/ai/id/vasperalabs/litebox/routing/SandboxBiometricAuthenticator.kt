package ai.id.vasperalabs.litebox.routing

import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.webkit.WebViewFeature
import ai.id.vasperalabs.litebox.feature.admin.BiometricCapabilityGateway

/** Outcome emitted by [SandboxBiometricAuthenticator.authenticate]. */
sealed interface BiometricAuthOutcome {
    data object Succeeded : BiometricAuthOutcome
    data object Cancelled : BiometricAuthOutcome
    data object NoCredentialEnrolled : BiometricAuthOutcome
    data class Failed(val errorCode: Int, val message: CharSequence?) : BiometricAuthOutcome
}

/**
 * SDK 32+ platform [BiometricPrompt] and [BiometricManager] authenticator supporting biometric
 * (`BIOMETRIC_STRONG | BIOMETRIC_WEAK`) and device-credential (`DEVICE_CREDENTIAL`) unlock on
 * [ComponentActivity] without requiring `androidx.biometric` or `FragmentActivity`.
 *
 * Fails closed with [BiometricAuthOutcome.NoCredentialEnrolled] when no device lock is enrolled.
 */
class SandboxBiometricAuthenticator(
    private val activity: ComponentActivity,
) {
    /** Returns `true` only when biometric or device-credential authentication is enrolled and ready. */
    fun canAuthenticate(): Boolean = canAuthenticate(activity)

    /**
     * Launches the system [BiometricPrompt] bound to [cancellationSignal] and delivers the terminal
     * [BiometricAuthOutcome] to [onOutcome].
     */
    fun authenticate(
        title: CharSequence,
        subtitle: CharSequence? = null,
        cancellationSignal: CancellationSignal = CancellationSignal(),
        onRetryableFailure: () -> Unit = {},
        onOutcome: (BiometricAuthOutcome) -> Unit,
    ): CancellationSignal {
        if (!canAuthenticate()) {
            onOutcome(BiometricAuthOutcome.NoCredentialEnrolled)
            return cancellationSignal
        }

        val builder = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setAllowedAuthenticators(ALLOWED_AUTHENTICATORS)
        if (!subtitle.isNullOrBlank()) {
            builder.setSubtitle(subtitle)
        }

        val prompt = try {
            builder.build()
        } catch (t: Throwable) {
            onOutcome(BiometricAuthOutcome.Failed(errorCode = -1, message = t.message))
            return cancellationSignal
        }

        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                onOutcome(BiometricAuthOutcome.Succeeded)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                val outcome = when (errorCode) {
                    BiometricPrompt.BIOMETRIC_ERROR_CANCELED,
                    BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED,
                    -> BiometricAuthOutcome.Cancelled

                    BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS,
                    BiometricPrompt.BIOMETRIC_ERROR_NO_DEVICE_CREDENTIAL,
                    -> BiometricAuthOutcome.NoCredentialEnrolled

                    else -> BiometricAuthOutcome.Failed(errorCode = errorCode, message = errString)
                }
                onOutcome(outcome)
            }

            override fun onAuthenticationFailed() {
                onRetryableFailure()
            }
        }

        try {
            prompt.authenticate(cancellationSignal, activity.mainExecutor, callback)
        } catch (t: Throwable) {
            onOutcome(BiometricAuthOutcome.Failed(errorCode = -1, message = t.message))
        }
        return cancellationSignal
    }

    companion object {
        const val ALLOWED_AUTHENTICATORS: Int =
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL

        /** Returns `true` only when [BiometricManager.canAuthenticate] reports `BIOMETRIC_SUCCESS`. */
        fun canAuthenticate(context: Context): Boolean {
            val manager = context.getSystemService(BiometricManager::class.java) ?: return false
            return runCatching {
                manager.canAuthenticate(ALLOWED_AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS
            }.getOrDefault(false)
        }

        /** Returns an [Intent] opening Android Security Settings to enroll a PIN/biometric lock. */
        fun buildSecuritySettingsIntent(): Intent = Intent(Settings.ACTION_SECURITY_SETTINGS)
    }
}

/** Android [BiometricCapabilityGateway] probing platform biometrics and WebView `MULTI_PROFILE`. */
class AndroidBiometricCapabilityGateway(
    context: Context,
) : BiometricCapabilityGateway {
    private val appContext: Context = context.applicationContext ?: context

    override fun canAuthenticateWithBiometricOrDeviceCredential(): Boolean =
        SandboxBiometricAuthenticator.canAuthenticate(appContext)

    override fun isMultiProfileSupported(): Boolean = runCatching {
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
    }.getOrDefault(false)
}
