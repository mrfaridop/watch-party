package com.watchparty.app.core.security

import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Biometric / device-credential App Lock powered by AndroidX Biometric 1.1.0.
 * Safely degrades when a device has no screen lock or biometric sensor enrolled.
 */
object AppLockManager {

    private val _locked = MutableStateFlow(false)
    val lockedFlow: StateFlow<Boolean> = _locked.asStateFlow()

    @Volatile
    private var lastBackgroundedAtMs: Long = 0L

    @Volatile
    var isAuthenticating: Boolean = false
        private set

    private fun allowedAuthenticators(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            BiometricManager.Authenticators.BIOMETRIC_WEAK
        }

    fun canAuthenticate(context: Context): Boolean {
        val mgr = BiometricManager.from(context)
        return mgr.canAuthenticate(allowedAuthenticators()) == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun markLockedIfEnabled(context: Context, enabled: Boolean) {
        if (enabled && canAuthenticate(context)) {
            _locked.value = true
        } else {
            _locked.value = false
        }
    }

    fun onAppBackgrounded() {
        lastBackgroundedAtMs = System.currentTimeMillis()
    }

    fun onAppResumed(context: Context, enabled: Boolean, timeoutSec: Int) {
        if (!enabled || !canAuthenticate(context)) {
            _locked.value = false
            return
        }
        val bgAt = lastBackgroundedAtMs
        if (bgAt <= 0L) return
        val elapsedSec = (System.currentTimeMillis() - bgAt) / 1000L
        if (timeoutSec <= 0 || elapsedSec >= timeoutSec) {
            _locked.value = true
        }
    }

    fun unlock() {
        lastBackgroundedAtMs = 0L
        _locked.value = false
    }

    fun authenticate(
        activity: FragmentActivity,
        title: String = "Unlock Watch Party",
        subtitle: String = "Verify your identity to continue",
        onResult: (success: Boolean, errorMessage: String?) -> Unit,
    ) {
        isAuthenticating = true
        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                isAuthenticating = false
                unlock()
                onResult(true, null)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                isAuthenticating = false
                if (errorCode == BiometricPrompt.ERROR_NO_BIOMETRICS ||
                    errorCode == BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL ||
                    errorCode == BiometricPrompt.ERROR_HW_NOT_PRESENT
                ) {
                    unlock()
                    onResult(true, null)
                } else {
                    onResult(false, errString.toString())
                }
            }

            override fun onAuthenticationFailed() {
                // Keep prompt open for retry.
            }
        }

        val prompt = BiometricPrompt(activity, executor, callback)
        val infoBuilder = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            infoBuilder.setAllowedAuthenticators(allowedAuthenticators())
        } else {
            infoBuilder.setNegativeButtonText("Cancel")
        }
        try {
            prompt.authenticate(infoBuilder.build())
        } catch (t: Throwable) {
            isAuthenticating = false
            onResult(false, t.message ?: "Unable to start biometric prompt")
        }
    }
}
