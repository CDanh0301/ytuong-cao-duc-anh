package com.example.test2.shared.usecases.photo

import com.example.test2.shared.repository.IPhotoRepository
import com.example.test2.shared.usecases.FtsIndexPort
import com.example.test2.shared.usecases.QueueSyncPort

/**
 * Use case for batch editing selected photos (favorite status, categories, folders)
 * while keeping SQLite queue metadata and FTS5 search indexes synchronized.
 */
class BatchEditPhotosUseCase(
    private val repository: IPhotoRepository,
    private val ftsIndexPort: FtsIndexPort,
    private val queueSyncPort: QueueSyncPort? = null
) {
    fun setFavorite(photoIds: Collection<String>, isFavorite: Boolean): Int {
        return repository.setPhotosFavorite(photoIds, isFavorite)
    }

    fun assignCategory(photoIds: Collection<String>, categoryId: String): Int {
        val idSet = photoIds.toSet()
        if (idSet.isEmpty() || categoryId.isBlank()) return 0
        val updatedCount = repository.assignPhotosToCategory(idSet, categoryId)
        if (updatedCount > 0) {
            syncCategoryAndFts(idSet)
        }
        return updatedCount
    }

    fun removeCategory(photoIds: Collection<String>, categoryId: String): Int {
        val idSet = photoIds.toSet()
        if (idSet.isEmpty() || categoryId.isBlank()) return 0
        val updatedCount = repository.removePhotosFromCategory(idSet, categoryId)
        if (updatedCount > 0) {
            syncCategoryAndFts(idSet)
        }
        return updatedCount
    }

    private fun syncCategoryAndFts(photoIds: Set<String>) {
        val categoriesById = repository.categories.value.associateBy { it.id }
        val updatedPhotos = repository.photos.value.filter { it.id in photoIds }
        val byFirstCategory = updatedPhotos.groupBy { it.categoryIds.firstOrNull() }
        for ((firstCatId, groupPhotos) in byFirstCategory) {
            queueSyncPort?.updatePhotosCategoryInQueue(
                photoIds = groupPhotos.map { it.id },
                targetCategoryId = firstCatId,
                lockCategory = true
            )
        }
        for (photo in updatedPhotos) {
            val categoryNames = photo.categoryIds.mapNotNull { categoriesById[it]?.name }.joinToString(" ")
            ftsIndexPort.indexPhotoFts(
                photoId = photo.id,
                title = photo.title,
                scrubbedText = photo.piiScrubbedText ?: photo.description,
                intent = photo.detectedIntent ?: "",
                categoryNames = categoryNames,
                semanticTags = photo.semanticTags.joinToString(" ")
            )
        }
    }
}
