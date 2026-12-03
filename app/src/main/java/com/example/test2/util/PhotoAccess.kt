package com.example.test2.util

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/** How much of the device photo library the user has shared with the app. */
enum class PhotoAccess {
    NONE,

    /** Android 14+: only the photos the user picked in the system dialog. */
    LIMITED,
    FULL;

    companion object {
        fun current(context: Context): PhotoAccess {
            fun granted(permission: String) =
                ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

            return when {
                Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ->
                    if (granted(Manifest.permission.READ_EXTERNAL_STORAGE)) FULL else NONE
                granted(Manifest.permission.READ_MEDIA_IMAGES) -> FULL
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                    granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> LIMITED
                else -> NONE
            }
        }

        fun photoPermissions(): List<String> = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> listOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> listOf(Manifest.permission.READ_MEDIA_IMAGES)
            else -> listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }
}
