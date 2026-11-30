package com.example.test2.presentation.gallery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.test2.ai.ScreenshotSyncOrchestrator
import com.example.test2.presentation.main.MainNavigationState
import com.example.test2.presentation.vault.VaultStateStore
import com.example.test2.shared.models.ActionCard
import com.example.test2.shared.models.ActionCardType
import com.example.test2.shared.models.Category
import com.example.test2.shared.models.Folder
import com.example.test2.shared.models.Photo
import com.example.test2.shared.models.PhotoFilter
import com.example.test2.shared.models.UserAccountTier
import com.example.test2.shared.repository.IPhotoRepository
import com.example.test2.shared.usecases.MetadataSyncPort
import com.example.test2.shared.usecases.photo.ActionCardsUseCase
import com.example.test2.shared.usecases.photo.BatchEditPhotosUseCase
import com.example.test2.shared.usecases.photo.DeletePhotoUseCase
import com.example.test2.shared.usecases.photo.DeletePhotosOutcome
import com.example.test2.shared.usecases.photo.ImportPhotosUseCase
import com.example.test2.shared.usecases.photo.ScanSinglePhotoUseCase
import com.example.test2.shared.usecases.photo.ToggleFavoriteUseCase
import com.example.test2.shared.usecases.photo.UpdatePhotoDetailsUseCase
import com.example.test2.shared.usecases.search.SearchPhotosUseCase
import com.example.test2.shared.usecases.settings.ToggleUserTierUseCase
import com.example.test2.ui.AppTab
import com.example.test2.ui.GalleryDisplayMode
import com.example.test2.util.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Pure MVVM ViewModel dedicated to Gallery display, search, multi-select batch editing,
 * action card filtering, photo viewer/settings, and imports.
 */
class GalleryViewModel(
    private val repository: IPhotoRepository,
    private val navigationState: MainNavigationState,
    private val vaultState: VaultStateStore,
    private val orchestrator: ScreenshotSyncOrchestrator,
    private val deletePhotoUseCase: DeletePhotoUseCase,
    private val batchEditPhotosUseCase: BatchEditPhotosUseCase,
    private val toggleFavoriteUseCase: ToggleFavoriteUseCase,
    private val importPhotosUseCase: ImportPhotosUseCase,
    private val searchPhotosUseCase: SearchPhotosUseCase,
    private val updatePhotoDetailsUseCase: UpdatePhotoDetailsUseCase,
    private val scanSinglePhotoUseCase: ScanSinglePhotoUseCase,
    private val actionCardsUseCase: ActionCardsUseCase,
    private val toggleUserTierUseCase: ToggleUserTierUseCase,
    private val metadataSync: MetadataSyncPort
) : ViewModel() {

    val photos: StateFlow<List<Photo>> = repository.photos
    val filteredPhotos: StateFlow<List<Photo>> = repository.filteredPhotos
    val folders: StateFlow<List<Folder>> = repository.folders
    val categories: StateFlow<List<Category>> = repository.categories
    val currentFilter: StateFlow<PhotoFilter> = repository.currentFilter
    val accountTier: StateFlow<UserAccountTier> = repository.accountTier

    private val _events = MutableSharedFlow<GalleryUiEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<GalleryUiEvent> = _events.asSharedFlow()

    private val displayMode = MutableStateFlow(GalleryDisplayMode.BIG_PREVIEW)
    private val photoSettingsId = MutableStateFlow<String?>(null)
    private val photosToConfirmDelete = MutableStateFlow<List<Photo>>(emptyList())
    private val rawSelectedPhotoIds = MutableStateFlow<Set<String>>(emptySet())
    private val batchCategoryDialogMode = MutableStateFlow<BatchCategoryDialogMode?>(null)
    private val semanticMatchScores = MutableStateFlow<Map<String, Float>>(emptyMap())
    private val isLocalBusy = MutableStateFlow(false)
    private val errorMessage = MutableStateFlow<String?>(null)

    private var pendingConsentDeletePhotos: List<Photo> = emptyList()

    private val validSelectedPhotoIds = combine(
        rawSelectedPhotoIds,
        repository.photos
    ) { selected, allPhotos ->
        if (selected.isEmpty()) {
            emptySet()
        } else {
            val validIds = allPhotos.map { it.id }.toSet()
            selected.intersect(validIds)
        }
    }

    private val resolvedPhotoSettings = combine(
        photoSettingsId,
        repository.photos
    ) { targetId, allPhotos ->
        if (targetId == null) null else allPhotos.firstOrNull { it.id == targetId }
    }

    private val repoMetadataFlow = combine(
        repository.photos,
        repository.folders,
        repository.categories,
        repository.accountTier
    ) { allPhotos, allFolders, allCategories, tier ->
        GalleryUiState(
            allPhotosCount = allPhotos.size,
            folders = allFolders,
            categories = allCategories,
            accountTier = tier
        )
    }

    private val filterDisplayFlow = combine(
        repository.filteredPhotos,
        repository.currentFilter,
        displayMode,
        semanticMatchScores,
        orchestrator.isVectorIndexing
    ) { filtered, filter, mode, scores, indexing ->
        GalleryUiState(
            photos = filtered,
            activeFilter = filter,
            searchQuery = filter.searchQuery,
            displayMode = mode,
            semanticMatchScores = scores,
            isVectorIndexing = indexing,
            activeActionCardType = filter.actionCardType ?: ActionCardType.ALL
        )
    }

    private data class ModalBundle(
        val viewerId: String?,
        val settings: Photo?,
        val confirmDelete: List<Photo>,
        val cardCounts: Map<ActionCardType, Int>,
        val error: String?
    )

    private val modalStateFlow = combine(
        navigationState.viewingPhotoId,
        resolvedPhotoSettings,
        photosToConfirmDelete,
        orchestrator.actionCardPhotoCounts,
        errorMessage
    ) { viewerId, settings, confirmDelete, cardCounts, err ->
        ModalBundle(viewerId, settings, confirmDelete, cardCounts, err)
    }

    private val selectionBundleFlow = combine(
        validSelectedPhotoIds,
        batchCategoryDialogMode
    ) { selectedIds, categoryMode ->
        Pair(selectedIds, categoryMode)
    }

    private val syncStatusFlow = combine(
        orchestrator.isScanning,
        isLocalBusy,
        orchestrator.pendingAiCount
    ) { scanning, localBusy, pending ->
        Triple(scanning || localBusy, pending, Unit)
    }

    val uiState: StateFlow<GalleryUiState> = combine(
        repoMetadataFlow,
        filterDisplayFlow,
        modalStateFlow,
        selectionBundleFlow,
        syncStatusFlow
    ) { meta, base, modals, selection, status ->
        base.copy(
            allPhotosCount = meta.allPhotosCount,
            folders = meta.folders,
            categories = meta.categories,
            accountTier = meta.accountTier,
            viewerPhotoId = modals.viewerId,
            photoSettings = modals.settings,
            photosToConfirmDelete = modals.confirmDelete,
            selectedPhotoIds = selection.first,
            batchCategoryDialogMode = selection.second,
            actionCardPhotoCounts = modals.cardCounts,
            isLoading = status.first,
            pendingAiCount = status.second,
            error = modals.error
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, GalleryUiState())

    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            vaultState.restoredPhotoIdEvents.collect { (oldId, newId) ->
                if (photoSettingsId.value == oldId) {
                    photoSettingsId.value = newId
                }
            }
        }
        viewModelScope.launch {
            repository.photos.collect { allPhotos ->
                val validIds = allPhotos.map { it.id }.toSet()
                val viewerId = navigationState.viewingPhotoId.value
                if (viewerId != null && viewerId !in validIds) {
                    navigationState.viewingPhotoId.value = null
                }
                val settingsId = photoSettingsId.value
                if (settingsId != null && settingsId !in validIds) {
                    photoSettingsId.value = null
                }
                val currentSelection = rawSelectedPhotoIds.value
                if (currentSelection.isNotEmpty()) {
                    val pruned = currentSelection.intersect(validIds)
                    if (pruned.size != currentSelection.size) {
                        rawSelectedPhotoIds.value = pruned
                    }
                }
            }
        }
    }

    fun dismissError() {
        errorMessage.value = null
    }

    fun setDisplayMode(mode: GalleryDisplayMode) {
        displayMode.value = mode
    }

    fun viewPhoto(photo: Photo?) {
        navigationState.viewingPhotoId.value = photo?.id
    }

    fun closePhotoViewer() {
        navigationState.viewingPhotoId.value = null
        photoSettingsId.value = null
    }

    fun openPhotoSettings(photo: Photo) {
        photoSettingsId.value = photo.id
    }

    fun closePhotoSettings() {
        photoSettingsId.value = null
    }

    // --- Multi-Select & Batch Actions ---

    fun enterSelectionMode(photoId: String) {
        rawSelectedPhotoIds.value = rawSelectedPhotoIds.value + photoId
    }

    fun togglePhotoSelection(photoId: String) {
        val current = rawSelectedPhotoIds.value
        rawSelectedPhotoIds.value = if (photoId in current) current - photoId else current + photoId
    }

    fun selectAllVisible() {
        val visibleIds = repository.filteredPhotos.value.map { it.id }.toSet()
        rawSelectedPhotoIds.value = visibleIds
    }

    fun clearSelection() {
        rawSelectedPhotoIds.value = emptySet()
        batchCategoryDialogMode.value = null
    }

    fun getSelectedPhotos(): List<Photo> {
        val selected = rawSelectedPhotoIds.value
        if (selected.isEmpty()) return emptyList()
        return repository.photos.value.filter { it.id in selected }
    }

    fun batchSetFavorite(isFavorite: Boolean) {
        val selected = rawSelectedPhotoIds.value
        if (selected.isEmpty()) return
        val updated = batchEditPhotosUseCase.setFavorite(selected, isFavorite)
        if (updated > 0) {
            metadataSync.markMetadataDirty()
        }
        val msg = if (isFavorite) "Đã thêm $updated ảnh vào Yêu thích" else "Đã bỏ Yêu thích $updated ảnh"
        _events.tryEmit(GalleryUiEvent.ShowMessage(msg))
    }

    fun openBatchAssignCategoryDialog() {
        if (rawSelectedPhotoIds.value.isNotEmpty()) {
            batchCategoryDialogMode.value = BatchCategoryDialogMode.ASSIGN
        }
    }

    fun openBatchRemoveCategoryDialog() {
        if (rawSelectedPhotoIds.value.isNotEmpty()) {
            batchCategoryDialogMode.value = BatchCategoryDialogMode.REMOVE
        }
    }

    fun dismissBatchCategoryDialog() {
        batchCategoryDialogMode.value = null
    }

    fun batchAssignCategory(categoryId: String) {
        val selected = rawSelectedPhotoIds.value
        batchCategoryDialogMode.value = null
        if (selected.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val updated = batchEditPhotosUseCase.assignCategory(selected, categoryId)
            metadataSync.markMetadataDirty()
            val catName = repository.categories.value.firstOrNull { it.id == categoryId }?.name ?: "danh mục"
            val msg = if (updated > 0) "Đã gán '$catName' cho $updated ảnh" else "Các ảnh đã chọn đều đã có '$catName'"
            _events.tryEmit(GalleryUiEvent.ShowMessage(msg))
        }
    }

    fun batchRemoveCategory(categoryId: String) {
        val selected = rawSelectedPhotoIds.value
        batchCategoryDialogMode.value = null
        if (selected.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val updated = batchEditPhotosUseCase.removeCategory(selected, categoryId)
            metadataSync.markMetadataDirty()
            val catName = repository.categories.value.firstOrNull { it.id == categoryId }?.name ?: "danh mục"
            val msg = if (updated > 0) "Đã bỏ '$catName' khỏi $updated ảnh" else "Không có ảnh nào trong lựa chọn thuộc '$catName'"
            _events.tryEmit(GalleryUiEvent.ShowMessage(msg))
        }
    }

    // --- Real Device + Repository Deletion Flow ---

    fun requestDeletePhoto(photo: Photo) {
        requestDeletePhotos(listOf(photo))
    }

    fun requestBatchDeleteSelected() {
        val selected = getSelectedPhotos()
        if (selected.isNotEmpty()) {
            requestDeletePhotos(selected)
        }
    }

    private fun requestDeletePhotos(targets: List<Photo>) {
        if (targets.isEmpty()) return
        viewModelScope.launch {
            try {
                if (deletePhotoUseCase.requiresPlatformConsent(targets)) {
                    // Only show the OS confirmation dialog (avoid double confirmation prompt)
                    executeDeletePhotos(targets)
                } else {
                    photosToConfirmDelete.value = targets
                }
            } catch (e: Exception) {
                AppLogger.e("GalleryViewModel", "Failed preparing photo delete", e)
                errorMessage.value = "Không thể xóa ảnh"
            }
        }
    }

    fun dismissConfirmDelete() {
        photosToConfirmDelete.value = emptyList()
    }

    fun confirmPendingDelete() {
        val targets = photosToConfirmDelete.value
        photosToConfirmDelete.value = emptyList()
        if (targets.isNotEmpty()) {
            viewModelScope.launch {
                executeDeletePhotos(targets)
            }
        }
    }

    private suspend fun executeDeletePhotos(targets: List<Photo>) {
        try {
            when (val outcome = deletePhotoUseCase.deletePhotos(targets)) {
                is DeletePhotosOutcome.Completed -> {
                    onDeletionCompleted(targets, outcome.deletedCount, outcome.failedCount)
                }
                is DeletePhotosOutcome.RequiresPlatformConsent -> {
                    pendingConsentDeletePhotos = outcome.pendingPhotos
                    val consentUris = outcome.consentUris
                    // Refresh UI if any missing/already-deleted URIs were finalized immediately
                    if (outcome.pendingPhotos.size < targets.size) {
                        metadataSync.markMetadataDirty()
                        orchestrator.refreshActionCardCounts()
                    }
                    _events.tryEmit(GalleryUiEvent.RequestMediaStoreDelete(consentUris))
                }
            }
        } catch (e: Exception) {
            AppLogger.e("GalleryViewModel", "Failed deleting photos", e)
            errorMessage.value = "Không thể xóa ảnh"
        }
    }

    fun onMediaStoreDeleteResult(granted: Boolean) {
        val pending = pendingConsentDeletePhotos
        pendingConsentDeletePhotos = emptyList()
        if (!granted || pending.isEmpty()) {
            return
        }
        viewModelScope.launch {
            try {
                val deletedCount = deletePhotoUseCase.finalizeDeletion(pending)
                onDeletionCompleted(pending, deletedCount, pending.size - deletedCount)
            } catch (e: Exception) {
                AppLogger.e("GalleryViewModel", "Failed finalizing MediaStore deletion", e)
                errorMessage.value = "Không thể hoàn tất xóa ảnh"
            }
        }
    }

    private suspend fun onDeletionCompleted(targets: List<Photo>, deletedCount: Int, failedCount: Int) {
        val targetIds = targets.map { it.id }.toSet()
        if (deletedCount > 0) {
            metadataSync.markMetadataDirty()
            orchestrator.refreshActionCardCounts()
            if (navigationState.viewingPhotoId.value in targetIds) {
                navigationState.viewingPhotoId.value = null
            }
            if (photoSettingsId.value in targetIds) {
                photoSettingsId.value = null
            }
            val currentSelection = rawSelectedPhotoIds.value
            if (currentSelection.isNotEmpty()) {
                rawSelectedPhotoIds.value = currentSelection - targetIds
            }
        }
        if (failedCount > 0) {
            errorMessage.value = "Không thể xóa $failedCount ảnh"
        }
    }

    // --- Single Photo & Metadata Operations ---

    fun scanSinglePhoto(photoId: String) {
        viewModelScope.launch {
            isLocalBusy.value = true
            try {
                val updated = scanSinglePhotoUseCase(photoId)
                if (updated != null) {
                    metadataSync.markMetadataDirty()
                }
            } catch (e: Exception) {
                AppLogger.e("GalleryViewModel", "Failed scanning single photo $photoId", e)
                errorMessage.value = "Không thể quét lại ảnh"
            } finally {
                isLocalBusy.value = false
            }
        }
    }

    fun importPhotos(uriStrings: List<String>) {
        if (uriStrings.isEmpty()) return
        viewModelScope.launch {
            isLocalBusy.value = true
            try {
                val targetFolderId = repository.currentFilter.value.folderId
                val targetCategoryIds = repository.currentFilter.value.categoryId?.let { setOf(it) } ?: emptySet()
                importPhotosUseCase(
                    uriStrings = uriStrings,
                    targetFolderId = targetFolderId,
                    targetCategoryIds = targetCategoryIds,
                    baseTimestampMillis = System.currentTimeMillis()
                )
                metadataSync.markMetadataDirty()
            } catch (e: Exception) {
                AppLogger.e("GalleryViewModel", "Failed importing photos", e)
                errorMessage.value = "Không thể nhập ảnh đã chọn"
            } finally {
                isLocalBusy.value = false
            }
        }
    }

    fun toggleFavorite(photoId: String) {
        toggleFavoriteUseCase(photoId)
        metadataSync.markMetadataDirty()
    }

    fun toggleFavoriteFilter() = repository.toggleFavoriteFilter()

    fun toggleUserTier(isPro: Boolean) {
        val activeQuery = toggleUserTierUseCase(isPro)
        metadataSync.markMetadataDirty()
        if (activeQuery.isNotBlank()) {
            setSearchQuery(activeQuery)
        }
    }

    fun updatePhotoDetails(
        photoId: String,
        title: String,
        description: String,
        folderId: String,
        categoryIds: Set<String>,
        isFavorite: Boolean? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                updatePhotoDetailsUseCase(photoId, title, description, folderId, categoryIds, isFavorite)
                metadataSync.markMetadataDirty()
            } catch (e: Exception) {
                AppLogger.e("GalleryViewModel", "Failed updating photo details $photoId", e)
                errorMessage.value = "Không thể cập nhật thông tin ảnh"
            }
        }
    }

    fun filterByCategory(categoryId: String?) {
        repository.setCategoryFilter(categoryId)
        navigationState.activeTab.value = AppTab.PHOTOS
    }

    fun setActionCardFilter(type: ActionCardType) {
        if (type == ActionCardType.ALL) {
            repository.setActionCardFilter(null, null)
            return
        }
        repository.setActionCardFilter(type, null)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val matchingIds = actionCardsUseCase.getPhotoIdsByType(type)
                if (repository.currentFilter.value.actionCardType == type) {
                    repository.setActionCardFilter(type, matchingIds)
                }
            } catch (e: Exception) {
                AppLogger.e("GalleryViewModel", "Failed filtering by action card $type", e)
            }
        }
    }

    fun getActionCardsForPhoto(photoId: String): List<ActionCard> =
        actionCardsUseCase.getActionCardsForPhoto(photoId)

    fun observeActionCards(photoId: String): Flow<List<ActionCard>> =
        actionCardsUseCase.observeActionCards(photoId).flowOn(Dispatchers.IO)

    fun setSearchQuery(query: String) {
        searchJob?.cancel()
        searchJob = viewModelScope.launch(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) {
                semanticMatchScores.value = emptyMap()
                searchPhotosUseCase("")
                return@launch
            }
            delay(400)
            try {
                val result = searchPhotosUseCase(query)
                semanticMatchScores.value = result.semanticMatchScores
            } catch (e: Exception) {
                AppLogger.e("GalleryViewModel", "Search failed for '$query'", e)
                errorMessage.value = "Tìm kiếm gặp lỗi"
            }
        }
    }

    fun clearFilters() {
        repository.clearFilters()
    }
}
