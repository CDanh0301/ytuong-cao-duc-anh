package com.example.test2.data.local.prefs

import android.content.Context

/** Remembers which permission prompts were already shown so the app never nags on every launch. */
class PhotoAccessPrefsDataSource(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("photo_access", Context.MODE_PRIVATE)

    var rationaleShown: Boolean
        get() = prefs.getBoolean("rationale_shown", false)
        set(value) = prefs.edit().putBoolean("rationale_shown", value).apply()

    var notificationsRequested: Boolean
        get() = prefs.getBoolean("notifications_requested", false)
        set(value) = prefs.edit().putBoolean("notifications_requested", value).apply()

    /** Photos the app knows but currently cannot see; the home screen widget must not count them. */
    fun getHiddenPhotoIds(): Set<String> = prefs.getStringSet("hidden_photo_ids", null)?.toSet().orEmpty()

    fun setHiddenPhotoIds(ids: Set<String>) {
        if (ids != getHiddenPhotoIds()) prefs.edit().putStringSet("hidden_photo_ids", HashSet(ids)).apply()
    }
}
