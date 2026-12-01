package com.example.test2.presentation.vault

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.test2.security.IVaultManager
import com.example.test2.shared.models.Photo
import com.example.test2.shared.repository.IPhotoRepository
import com.example.test2.shared.usecases.DeviceSecurityPort
import com.example.test2.shared.usecases.WidgetPort
import com.example.test2.storage.isEncryptedPath
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Pure MVVM ViewModel dedicated to Privacy Vault locking, consent/permission dialogs,
 * and photo vault/restore operations without coupling to Android UI/Context APIs.
 */
class VaultViewModel(
    private val repository: IPhotoRepository,
    private val vaultManager: IVaultManager,
    private val deviceSecurity: DeviceSecurityPort,
    private val vaultCoordinator: VaultActionCoordinator,
    private val widgetPort: WidgetPort,
    private val vaultState: VaultStateStore
) : ViewModel() {

    private val _events = MutableSharedFlow<VaultUiEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<VaultUiEvent> = _events.asSharedFlow()

    private val protectedCountFlow = repository.photos.map { list ->
        list.count { it.filePath.isEncryptedPath() || (it.isScreenshot && !it.filePath.startsWith("content://")) }
    }

    private val lockDialogsFlow = combine(
        vaultState.isVaultEnabled,
        vaultState.isAppUnlocked,
        vaultState.showPrivacyConsentDialog,
        vaultState.showMediaManagementDialog,
        vaultState.showEnableVaultScopeDialog
    ) { enabled, unlocked, consent, allFiles, scope ->
        VaultUiState(
            isVaultEnabled = enabled,
            isAppUnlocked = unlocked,
            showPrivacyConsentDialog = consent,
            showMediaManagementDialog = allFiles,
            showEnableVaultScopeDialog = scope
        )
    }

    private val restoreDialogsFlow = combine(
        vaultState.showDisableVaultDialog,
        vaultState.isRestoringPhotos,
        vaultState.restoreProgress,
        vaultState.showRestoreSuccessBanner,
        vaultState.showRequireDeviceLockDialog
    ) { disableDlg, restoring, progress, successBanner, requireLock ->
        VaultUiState(
            showDisableVaultDialog = disableDlg,
            isRestoringPhotos = restoring,
            restoreProgress = progress,
            showRestoreSuccessBanner = successBanner,
            showRequireDeviceLockDialog = requireLock
        )
    }

    val uiState: StateFlow<VaultUiState> = combine(
        lockDialogsFlow,
        restoreDialogsFlow,
        vaultState.showVaultPermissionDeniedBanner,
        protectedCountFlow
    ) { lockState, restoreState, deniedBanner, protectedCount ->
        lockState.copy(
            protectedPhotoCount = protectedCount,
            showDisableVaultDialog = restoreState.showDisableVaultDialog,
            isRestoringPhotos = restoreState.isRestoringPhotos,
            restoreProgress = restoreState.restoreProgress,
            showRestoreSuccessBanner = restoreState.showRestoreSuccessBanner,
            showRequireDeviceLockDialog = restoreState.showRequireDeviceLockDialog,
            showVaultPermissionDeniedBanner = deniedBanner
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, VaultUiState())

    fun requestBiometricUnlock() {
        _events.tryEmit(VaultUiEvent.RequestBiometricUnlock)
    }

    fun openMediaManagementSettings() {
        vaultState.showMediaManagementDialog.value = false
        _events.tryEmit(VaultUiEvent.OpenMediaManagementSettings)
    }

    fun openDeviceLockSettings() {
        vaultState.showRequireDeviceLockDialog.value = false
        _events.tryEmit(VaultUiEvent.OpenDeviceLockSettings)
    }

    fun dismissRequireDeviceLockDialog() { vaultState.showRequireDeviceLockDialog.value = false }
    fun dismissVaultPermissionDeniedBanner() { vaultState.showVaultPermissionDeniedBanner.value = null }
    fun dismissRestoreSuccessBanner() { vaultState.showRestoreSuccessBanner.value = null }
    fun dismissEnableVaultScopeDialog() { vaultState.showEnableVaultScopeDialog.value = false }
    fun dismissDisableVaultDialog() { vaultState.showDisableVaultDialog.value = false }

    /**
     * "Để sau": enable the vault anyway. Originals are then removed through a system
     * confirmation dialog the next time the app is in the foreground.
     */
    fun skipMediaManagement() {
        vaultState.showMediaManagementDialog.value = false
        val pendingScope = vaultManager.getPendingVaultScope() ?: return
        vaultManager.setPendingVaultScope(null)
        vaultCoordinator.activateVaultNow(pendingScope, viewModelScope)
    }

    // --- Removal of vaulted originals (scoped storage, no "All files access") ---

    private val isInForeground = MutableStateFlow(false)
    private var removalInFlight: List<String>? = null
    private val declinedThisSession = mutableSetOf<String>()

    init {
        observePendingOriginalRemovals()
    }

    @OptIn(FlowPreview::class)
    private fun observePendingOriginalRemovals() {
        viewModelScope.launch {
            // Only prompt while the app is visible and the vault lock screen is not showing.
            combine(
                vaultManager.pendingOriginalRemovals,
                isInForeground,
                vaultState.isAppUnlocked
            ) { pending, foreground, unlocked ->
                if (foreground && unlocked) pending else emptySet()
            }
                .debounce(ORIGINAL_REMOVAL_DEBOUNCE_MS)
                .collect { candidates ->
                    if (candidates.isEmpty() || removalInFlight != null) return@collect
                    val live = vaultManager.prunePendingOriginalRemovals() - declinedThisSession
                    if (live.isNotEmpty() && isInForeground.value && vaultState.isAppUnlocked.value && removalInFlight == null) {
                        val batch = live.toList()
                        removalInFlight = batch
                        _events.tryEmit(VaultUiEvent.RequestOriginalRemoval(batch))
                    }
                }
        }
    }

    fun onAppForegroundChanged(foreground: Boolean) {
        isInForeground.value = foreground
    }

    fun onOriginalRemovalResult(deleted: Boolean) {
        val batch = removalInFlight ?: return
        removalInFlight = null
        if (deleted) {
            vaultCoordinator.completeOriginalRemoval(batch, viewModelScope)
        } else {
            // Ask again on the next app start rather than nagging during this session.
            declinedThisSession.addAll(batch)
        }
    }

    fun onEnableVault() {
        vaultManager.setPromptedConsent(true)
        vaultState.showPrivacyConsentDialog.value = false
        if (!deviceSecurity.isDeviceSecure()) {
            vaultState.showRequireDeviceLockDialog.value = true
            return
        }
        confirmEnableVault(vaultAll = true)
    }

    fun onKeepStandard() {
        vaultManager.setVaultEnabled(false)
        vaultManager.setPromptedConsent(true)
        vaultState.isVaultEnabled.value = false
        vaultState.isAppUnlocked.value = true
        vaultState.showPrivacyConsentDialog.value = false
    }

    fun setVaultEnabled(enabled: Boolean) {
        if (!enabled) requestDisableVault() else requestEnableVault()
    }

    fun requestEnableVault() {
        if (!deviceSecurity.isDeviceSecure()) {
            vaultState.showRequireDeviceLockDialog.value = true
        } else {
            vaultState.showEnableVaultScopeDialog.value = true
        }
    }

    fun confirmEnableVault(vaultAll: Boolean) =
        vaultCoordinator.confirmEnableVault(vaultAll, viewModelScope)

    fun notifyAppBackgrounded() {
        vaultState.lastBackgroundTimestamp = System.currentTimeMillis()
    }

    fun unlockApp() {
        vaultState.isAppUnlocked.value = true
        vaultState.lastBackgroundTimestamp = 0L
    }

    fun requestDisableVault() {
        val vaultedCount = repository.photos.value.count {
            it.filePath.isEncryptedPath() || (it.isScreenshot && !it.filePath.startsWith("content://"))
        }
        if (vaultedCount > 0) {
            vaultState.showDisableVaultDialog.value = true
        } else {
            vaultManager.setVaultEnabled(false)
            vaultManager.clearAllRestoredExempts()
            vaultState.isVaultEnabled.value = false
            vaultState.isAppUnlocked.value = true
            vaultState.showDisableVaultDialog.value = false
            widgetPort.updateAll()
        }
    }

    fun restoreAllVaultedPhotos() = vaultCoordinator.restoreAllVaultedPhotos(viewModelScope)
    fun restoreSinglePhoto(photo: Photo) = vaultCoordinator.restoreSinglePhoto(photo, viewModelScope)
    fun vaultSinglePhoto(photo: Photo) = vaultCoordinator.vaultSinglePhoto(photo, viewModelScope)
    fun vaultMultiplePhotos(photos: List<Photo>, onCompleted: () -> Unit = {}) =
        vaultCoordinator.vaultMultiplePhotos(photos, viewModelScope, onCompleted)

    private companion object {
        const val ORIGINAL_REMOVAL_DEBOUNCE_MS = 1_500L
    }
}
