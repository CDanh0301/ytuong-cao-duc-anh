package com.example.test2.shared.usecases.housekeeping

import com.example.test2.shared.models.Photo
import com.example.test2.shared.repository.IPhotoRepository
import com.example.test2.shared.usecases.AgingMonitorPort
import com.example.test2.shared.usecases.PhotoStorageCleanerPort
import com.example.test2.shared.usecases.photo.DeletePhotoUseCase
import com.example.test2.shared.usecases.photo.DeletePhotosOutcome

/**
 * Use case for housekeeping aging screenshot detection, retention rule configuration, and clutter cleanup.
 */
class AgingCleanupUseCase(
    private val repository: IPhotoRepository,
    private val storageCleaner: PhotoStorageCleanerPort,
    private val agingMonitor: AgingMonitorPort,
    private val deletePhotoUseCase: DeletePhotoUseCase = DeletePhotoUseCase(repository, storageCleaner)
) {
    fun getAgingScreenshots(
        daysOld: Int = repository.agingSettings.value.effectiveDefaultRetentionDays(repository.accountTier.value.isPro),
        nowMillis: Long
    ): List<Photo> {
        return repository.getAgingPhotos(daysOld, nowMillis)
    }

    suspend fun requiresPlatformConsent(photosToClean: List<Photo>): Boolean {
        return deletePhotoUseCase.requiresPlatformConsent(photosToClean)
    }

    suspend fun cleanAgingScreenshotsWithOutcome(
        photosToClean: List<Photo>
    ): Pair<DeletePhotosOutcome, Triple<Long, Int, Long>> {
        val outcome = if (photosToClean.isNotEmpty()) {
            deletePhotoUseCase.deletePhotos(photosToClean)
        } else {
            DeletePhotosOutcome.Completed(0)
        }
        return outcome to agingMonitor.getLastCheckedInfo()
    }

    suspend fun finalizeAgingCleanup(photosToClean: List<Photo>): Triple<Long, Int, Long> {
        if (photosToClean.isNotEmpty()) {
            deletePhotoUseCase.finalizeDeletion(photosToClean)
        }
        return agingMonitor.getLastCheckedInfo()
    }

    suspend fun cleanAgingScreenshots(photosToClean: List<Photo>): Triple<Long, Int, Long> {
        if (photosToClean.isNotEmpty()) {
            deletePhotoUseCase.deletePhotos(photosToClean)
        }
        return agingMonitor.getLastCheckedInfo()
    }

    suspend fun runAgingScanNow(): Triple<Long, Int, Long> {
        return agingMonitor.checkAgingAndNotify(force = true)
    }

    suspend fun runCatchUpScanIfDue(): Triple<Long, Int, Long>? {
        return agingMonitor.checkAgingIfDue()
    }

    fun getLastCheckedInfo(): Triple<Long, Int, Long> {
        return agingMonitor.getLastCheckedInfo()
    }

    fun setDefaultRetentionDays(retentionDays: Int): Boolean {
        return repository.setDefaultRetentionDays(retentionDays)
    }

    fun setCategoryRetentionRule(categoryId: String, retentionDays: Int) {
        repository.setCategoryRetentionRule(categoryId, retentionDays)
    }
}
