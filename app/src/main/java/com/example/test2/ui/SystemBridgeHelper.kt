package com.example.test2.ui

import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Toast
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import com.example.test2.security.DeviceAuthManager
import com.example.test2.util.AppLogger

/**
 * UI-layer bridge for Android system Activities, biometric prompts, MediaStore delete requests,
 * and Settings intents so Activities stay free of direct security/manager plumbing.
 */
object SystemBridgeHelper {

    fun authenticateWithBiometrics(
        activity: FragmentActivity,
        onSuccess: () -> Unit,
        noCredentialMessage: String = "Thiết bị chưa cài đặt mã khóa màn hình (PIN/Vân tay). Vui lòng thiết lập trong Cài đặt của máy."
    ) {
        DeviceAuthManager.authenticate(
            activity = activity,
            onSuccess = onSuccess,
            onError = { errorCode, _ ->
                if (errorCode == BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL) {
                    Toast.makeText(activity, noCredentialMessage, Toast.LENGTH_LONG).show()
                }
            }
        )
    }

    fun buildMediaStoreDeleteIntentSender(
        activity: FragmentActivity,
        uriStrings: List<String>
    ): IntentSender? {
        if (uriStrings.isEmpty()) return null
        val uris = uriStrings.mapNotNull {
            try {
                Uri.parse(it)
            } catch (_: Exception) {
                null
            }
        }
        if (uris.isEmpty()) return null

        return try {
            MediaStore.createDeleteRequest(activity.contentResolver, uris).intentSender
        } catch (e: Exception) {
            AppLogger.w("SystemBridgeHelper", "Failed creating MediaStore delete request", e)
            null
        }
    }

    /**
     * Opens the "Media management" special access page (Android 12+). When granted, MediaStore
     * delete requests for vaulted originals complete without a confirmation dialog.
     */
    fun openMediaManagementSettings(activity: FragmentActivity) {
        val packageUri = Uri.fromParts("package", activity.packageName, null)
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA).apply { data = packageUri }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply { data = packageUri }
        }
        try {
            activity.startActivity(intent)
        } catch (e: Exception) {
            AppLogger.w("SystemBridgeHelper", "Failed to open media management settings", e)
            try {
                activity.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply { data = packageUri }
                )
            } catch (inner: Exception) {
                AppLogger.w("SystemBridgeHelper", "Failed to open app details settings", inner)
            }
        }
    }

    fun openAppSettings(activity: FragmentActivity) {
        try {
            activity.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", activity.packageName, null)
                )
            )
        } catch (e: Exception) {
            AppLogger.w("SystemBridgeHelper", "Failed to open app settings", e)
        }
    }

    fun openUrl(activity: FragmentActivity, url: String) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            AppLogger.w("SystemBridgeHelper", "Failed to open URL", e)
        }
    }

    fun openDeviceLockSettings(activity: FragmentActivity) {
        try {
            activity.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
        } catch (e: Exception) {
            AppLogger.w("SystemBridgeHelper", "Falling back to general settings", e)
            activity.startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }
}
