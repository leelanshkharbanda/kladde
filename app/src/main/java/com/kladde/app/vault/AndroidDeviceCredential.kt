package com.kladde.app.vault

import android.app.KeyguardManager
import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

object AndroidDeviceCredential {
    private const val ALLOWED_AUTHENTICATORS = BIOMETRIC_STRONG or DEVICE_CREDENTIAL

    fun status(context: Context): DeviceCredentialStatus {
        if (context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure != true) {
            return DeviceCredentialStatus.NOT_CONFIGURED
        }
        val manager = BiometricManager.from(context)
        return when (manager.canAuthenticate(ALLOWED_AUTHENTICATORS)) {
            BiometricManager.BIOMETRIC_SUCCESS -> DeviceCredentialStatus.AVAILABLE
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> DeviceCredentialStatus.NOT_CONFIGURED
            else -> DeviceCredentialStatus.UNAVAILABLE
        }
    }

    suspend fun authenticate(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
    ): AuthResult =
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { continuation ->
                val executor = ContextCompat.getMainExecutor(activity)
                val prompt =
                    BiometricPrompt(
                        activity,
                        executor,
                        object : BiometricPrompt.AuthenticationCallback() {
                            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                                if (continuation.isActive) continuation.resume(AuthResult.Success)
                            }

                            override fun onAuthenticationError(
                                errorCode: Int,
                                errString: CharSequence,
                            ) {
                                if (!continuation.isActive) return
                                val mapped =
                                    when (errorCode) {
                                        BiometricPrompt.ERROR_USER_CANCELED,
                                        BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                                        BiometricPrompt.ERROR_CANCELED,
                                        -> AuthResult.Cancelled

                                        BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL,
                                        BiometricPrompt.ERROR_NO_BIOMETRICS,
                                        -> AuthResult.NoCredential

                                        else -> AuthResult.Failed
                                    }
                                continuation.resume(mapped)
                            }
                        },
                    )
                val info =
                    BiometricPrompt.PromptInfo
                        .Builder()
                        .setTitle(title)
                        .setSubtitle(subtitle)
                        .setAllowedAuthenticators(ALLOWED_AUTHENTICATORS)
                        .build()
                continuation.invokeOnCancellation { executor.execute(prompt::cancelAuthentication) }
                if (continuation.isActive) prompt.authenticate(info)
            }
        }
}
