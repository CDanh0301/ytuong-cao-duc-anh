package com.example.test2.shared.usecases.photo

import com.example.test2.shared.models.Photo
import com.example.test2.shared.repository.IPhotoRepository
import com.example.test2.shared.usecases.PhotoStorageCleanerPort
import kotlinx.coroutines.delay

sealed class DeletePhotosOutcome {
    data class Completed(val deletedCount: Int, val failedCount: Int = 0) : DeletePhotosOutcome()
    data class RequiresPlatformConsent(
        val consentUris: List<String>,
        val pendingPhotos: List<Photo>
    ) : DeletePhotosOutcome()
}

/**
 * Use case for permanently deleting one or more photos from device MediaStore / private storage,
 * purging SQLite indexes, and updating repository state.
 */
class DeletePhotoUseCase(
    private val repository: IPhotoRepository,
    private val storageCleaner: PhotoStorageCleanerPort
) {
    suspend fun requiresPlatformConsent(photos: List<Photo>): Boolean {
        val contentUris = photos.map { it.filePath }.filter { it.startsWith("content://") }
        if (contentUris.isEmpty()) return false
        return storageCleaner.requiresPlatformDeleteConsent(contentUris)
    }

    suspend operator fun invoke(photo: Photo): DeletePhotosOutcome =
        deletePhotos(listOf(photo))

    suspend fun deletePhotos(photos: List<Photo>): DeletePhotosOutcome {
        if (photos.isEmpty()) return DeletePhotosOutcome.Completed(0)

        val publicPhotos = photos.filter { it.filePath.startsWith("content://") }
        val localPhotos = photos.filterNot { it.filePath.startsWith("content://") }

        if (publicPhotos.isEmpty()) {
            val deleted = finalizeDeletion(localPhotos)
            return DeletePhotosOutcome.Completed(
                deletedCount = deleted,
                failedCount = localPhotos.size - deleted
            )
        }

        storageCleaner.beginInternalMediaChange()
        var shouldDelayEvictionEnd = false
        val mediaResult = try {
            val result = storageCleaner.deleteMediaStoreItems(publicPhotos.map { it.filePath }.distinct())
            shouldDelayEvictionEnd = result.deletedUris.isNotEmpty()
            result
        } finally {
            if (shouldDelayEvictionEnd) {
                delay(300)
            }
            storageCleaner.endInternalMediaChange()
        }

        val confirmedPublicSet = (mediaResult.deletedUris + mediaResult.missingUris).toSet()
        val confirmedPublicPhotos = publicPhotos.filter { it.filePath in confirmedPublicSet }
        if (confirmedPublicPhotos.isNotEmpty()) {
            finalizeDeletion(confirmedPublicPhotos)
        }

        if (mediaResult.consentRequiredUris.isNotEmpty()) {
            val consentSet = mediaResult.consentRequiredUris.toSet()
            val pendingPublicPhotos = publicPhotos.filter { it.filePath in consentSet }
            return DeletePhotosOutcome.RequiresPlatformConsent(
                consentUris = mediaResult.consentRequiredUris,
                pendingPhotos = pendingPublicPhotos + localPhotos
            )
        }

        val deletedLocalCount = finalizeDeletion(localPhotos)
        val totalDeleted = confirmedPublicPhotos.size + deletedLocalCount
        val totalFailed = (publicPhotos.size - confirmedPublicPhotos.size) + (localPhotos.size - deletedLocalCount)
        return DeletePhotosOutcome.Completed(deletedCount = totalDeleted, failedCount = totalFailed)
    }

    suspend fun finalizeDeletion(photos: List<Photo>): Int {
        if (photos.isEmpty()) return 0
        val deletedIds = mutableListOf<String>()
        for (photo in photos) {
            if (!photo.filePath.startsWith("content://")) {
                val physicalDeleted = storageCleaner.deletePhysicalFile(photo.filePath)
                if (!physicalDeleted) continue
            }
            storageCleaner.purgePhotoData(photo.id)
            deletedIds.add(photo.id)
        }
        if (deletedIds.isNotEmpty()) {
            repository.batchDeletePhotos(deletedIds)
        }
        return deletedIds.size
    }
}
