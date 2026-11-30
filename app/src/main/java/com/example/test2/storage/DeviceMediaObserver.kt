package com.example.test2.storage

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.example.test2.security.IVaultManager
import com.example.test2.util.AppLogger

/**
 * Encapsulates Android MediaStore [ContentObserver] registration and trailing debouncing
 * so ViewModels do not directly couple to Android system content observer APIs.
 */
class DeviceMediaObserver(
    private val context: Context,
    private val vaultManager: IVaultManager,
    private val onMediaChanged: () -> Unit
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingScanRunnable = Runnable {
        if (!vaultManager.isInternalEvicting()) {
            onMediaChanged()
        }
    }
    private var contentObserver: ContentObserver? = null

    fun register() {
        if (contentObserver != null) return
        contentObserver = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                super.onChange(selfChange, uri)
                if (vaultManager.isInternalEvicting()) {
                    return
                }
                mainHandler.removeCallbacks(pendingScanRunnable)
                mainHandler.postDelayed(pendingScanRunnable, 600L)
            }
        }
        try {
            appContext.contentResolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                true,
                contentObserver!!
            )
        } catch (e: Exception) {
            AppLogger.w("DeviceMediaObserver", "Failed to register content observer", e)
        }
    }

    fun unregister() {
        mainHandler.removeCallbacks(pendingScanRunnable)
        contentObserver?.let {
            try {
                appContext.contentResolver.unregisterContentObserver(it)
            } catch (e: Exception) {
                AppLogger.w("DeviceMediaObserver", "Failed to unregister content observer", e)
            }
            contentObserver = null
        }
    }
}
