package com.example.test2.data.local.prefs

import android.content.Context
import android.content.SharedPreferences

/**
 * Local SharedPreferences data source for Privacy Vault settings and restore exemptions.
 */
class VaultPrefsDataSource(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun isVaultEnabled(): Boolean = prefs.getBoolean(KEY_VAULT_ENABLED, false)

    fun setVaultEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VAULT_ENABLED, enabled).commit()
    }

    fun getVaultScope(): String = prefs.getString(KEY_VAULT_SCOPE, SCOPE_ALL) ?: SCOPE_ALL

    fun setVaultScope(scope: String) {
        prefs.edit().putString(KEY_VAULT_SCOPE, scope).commit()
    }

    fun getPendingVaultScope(): String? = prefs.getString(KEY_PENDING_VAULT_SCOPE, null)

    fun setPendingVaultScope(scope: String?) {
        val editor = prefs.edit()
        if (scope == null) {
            editor.remove(KEY_PENDING_VAULT_SCOPE)
        } else {
            editor.putString(KEY_PENDING_VAULT_SCOPE, scope)
        }
        editor.commit()
    }

    fun getVaultEnabledSince(): Long = prefs.getLong(KEY_VAULT_ENABLED_SINCE, 0L)

    fun setVaultEnabledSince(timestamp: Long) {
        prefs.edit().putLong(KEY_VAULT_ENABLED_SINCE, timestamp).apply()
    }

    fun hasPromptedConsent(): Boolean = prefs.getBoolean(KEY_HAS_PROMPTED_CONSENT, false)

    fun setPromptedConsent(prompted: Boolean) {
        prefs.edit().putBoolean(KEY_HAS_PROMPTED_CONSENT, prompted).apply()
    }

    fun getRestoredExemptIds(): Set<String> {
        return prefs.getStringSet(KEY_RESTORED_EXEMPT_IDS, null)?.toSet() ?: emptySet()
    }

    fun saveRestoredExemptIds(ids: Set<String>) {
        prefs.edit().putStringSet(KEY_RESTORED_EXEMPT_IDS, HashSet(ids)).commit()
    }

    fun clearRestoredExemptIds() {
        prefs.edit().remove(KEY_RESTORED_EXEMPT_IDS).commit()
    }

    fun getPendingOriginalRemovals(): Set<String> {
        return prefs.getStringSet(KEY_PENDING_ORIGINAL_REMOVALS, null)?.toSet() ?: emptySet()
    }

    fun savePendingOriginalRemovals(uris: Set<String>) {
        prefs.edit().putStringSet(KEY_PENDING_ORIGINAL_REMOVALS, HashSet(uris)).commit()
    }

    /** Public source URI to the name of its encrypted copy. */
    fun getVaultedCopies(): Map<String, String> =
        prefs.getStringSet(KEY_VAULTED_COPIES, null).orEmpty()
            .filter { '|' in it }
            .associate { it.substringBeforeLast('|') to it.substringAfterLast('|') }

    fun saveVaultedCopies(copies: Map<String, String>) {
        prefs.edit().putStringSet(KEY_VAULTED_COPIES, copies.mapTo(HashSet()) { "${it.key}|${it.value}" }).commit()
    }

    companion object {
        private const val KEY_VAULTED_COPIES = "vaulted_copies"
        private const val KEY_PENDING_ORIGINAL_REMOVALS = "pending_original_removals"
        private const val PREF_NAME = "privacy_vault_prefs"
        private const val KEY_VAULT_ENABLED = "is_vault_enabled"
        private const val KEY_HAS_PROMPTED_CONSENT = "has_prompted_consent"
        private const val KEY_VAULT_SCOPE = "vault_scope"
        private const val KEY_VAULT_ENABLED_SINCE = "vault_enabled_since"
        private const val KEY_PENDING_VAULT_SCOPE = "pending_vault_scope"
        private const val KEY_RESTORED_EXEMPT_IDS = "restored_exempt_ids"

        const val SCOPE_ALL = "ALL"
        const val SCOPE_NEW_ONLY = "NEW_ONLY"
    }
}
