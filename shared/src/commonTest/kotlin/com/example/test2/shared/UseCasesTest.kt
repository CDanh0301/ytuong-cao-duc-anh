package com.example.test2.shared

import com.example.test2.shared.models.ActionCard
import com.example.test2.shared.models.ActionCardType
import com.example.test2.shared.models.Category
import com.example.test2.shared.models.Folder
import com.example.test2.shared.models.Photo
import com.example.test2.shared.repository.InMemoryPersistenceDriver
import com.example.test2.shared.repository.PhotoRepository
import com.example.test2.shared.usecases.ActionCardPort
import com.example.test2.shared.usecases.AgingMonitorPort
import com.example.test2.shared.usecases.DeviceScanOutput
import com.example.test2.shared.usecases.FtsIndexPort
import com.example.test2.shared.usecases.ImportedFileResult
import com.example.test2.shared.usecases.MediaScannerPort
import com.example.test2.shared.usecases.MediaStoreDeleteResult
import com.example.test2.shared.usecases.PhotoImportPort
import com.example.test2.shared.usecases.PhotoProcessingPort
import com.example.test2.shared.usecases.PhotoStorageCleanerPort
import com.example.test2.shared.usecases.QueueSyncPort
import com.example.test2.shared.usecases.RestoredFileResult
import com.example.test2.shared.usecases.RetroactiveCategorizerPort
import com.example.test2.shared.usecases.SearchOutput
import com.example.test2.shared.usecases.SemanticSearchPort
import com.example.test2.shared.usecases.VaultPort
import com.example.test2.shared.usecases.VaultedFileResult
import com.example.test2.shared.usecases.WidgetPort
import com.example.test2.shared.usecases.category.CreateCategoryUseCase
import com.example.test2.shared.usecases.category.DeleteCategoryUseCase
import com.example.test2.shared.usecases.category.RenameCategoryUseCase
import com.example.test2.shared.usecases.category.RetroactiveCategoryUseCase
import com.example.test2.shared.usecases.housekeeping.AgingCleanupUseCase
import com.example.test2.shared.usecases.housekeeping.MarkReminderCreatedUseCase
import com.example.test2.shared.usecases.photo.ActionCardsUseCase
import com.example.test2.shared.usecases.photo.BatchEditPhotosUseCase
import com.example.test2.shared.usecases.photo.DeletePhotoUseCase
import com.example.test2.shared.usecases.photo.DeletePhotosOutcome
import com.example.test2.shared.usecases.photo.ImportPhotosUseCase
import com.example.test2.shared.usecases.photo.ScanDevicePhotosUseCase
import com.example.test2.shared.usecases.photo.ScanSinglePhotoUseCase
import com.example.test2.shared.usecases.photo.ToggleFavoriteUseCase
import com.example.test2.shared.usecases.photo.UpdatePhotoDetailsUseCase
import com.example.test2.shared.usecases.photo.VaultPhotoUseCase
import com.example.test2.shared.usecases.search.SearchPhotosUseCase
import com.example.test2.shared.usecases.settings.ToggleUserTierUseCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class UseCasesTest {

    private class FakeVaultPort(
        var enabled: Boolean = false,
        var allFilesAccess: Boolean = true,
        var remainingEnc: Boolean = false,
        var failNextRestore: Boolean = false
    ) : VaultPort {
        val exemptIds = mutableSetOf<String>()
        var evictionBeginCount = 0
        var evictionEndCount = 0

        override fun isVaultEnabled(): Boolean = enabled
        override fun setVaultEnabled(enabled: Boolean) { this.enabled = enabled }
        override fun hasVaultStorageAccess(): Boolean = allFilesAccess
        override fun shouldAutoVaultPhoto(photoId: String, dateAddedMillis: Long): Boolean =
            enabled && photoId !in exemptIds
        override fun beginInternalEviction() { evictionBeginCount++ }
        override fun endInternalEviction() { evictionEndCount++ }
        override fun markRestoredExempt(photoIdOrMediaId: String) { exemptIds.add(photoIdOrMediaId) }
        override fun clearRestoredExempt(photoIdOrMediaId: String) { exemptIds.remove(photoIdOrMediaId) }
        override fun clearAllRestoredExempts() { exemptIds.clear() }
        override fun sanitizeRestoreFileName(rawTitle: String, encryptedFilePath: String, fallbackFileName: String): String =
            "${rawTitle.ifBlank { "Screenshot" }}.png"

        override suspend fun vaultAndEvictScreenshot(
            sourceUriString: String?,
            sourcePath: String,
            originalFileName: String
        ): VaultedFileResult {
            return VaultedFileResult(
                newFilePath = "/vault/${originalFileName}.enc",
                newFileName = "${originalFileName}.enc",
                fileSizeBytes = 2048L,
                isOriginalEvicted = true
            )
        }

        override suspend fun restoreAndEvictScreenshot(
            vaultedFilePath: String,
            originalFileName: String,
            originalDateAddedMillis: Long?,
            markExemptOnRestore: Boolean
        ): RestoredFileResult? {
            if (failNextRestore) {
                failNextRestore = false
                return null
            }
            val newId = 900L + originalFileName.hashCode().let { if (it < 0) -it else it } % 100
            return RestoredFileResult(
                newUri = "content://media/external/images/media/$newId",
                newFilePath = "content://media/external/images/media/$newId",
                newFileName = originalFileName,
                fileSizeBytes = 2048L,
                newMediaId = newId
            )
        }

        override fun hasRemainingEncryptedFiles(): Boolean = remainingEnc
    }

    private class FakeQueueSyncPort : QueueSyncPort {
        val syncedPaths = mutableListOf<Pair<String, String>>()
        val migrated = mutableListOf<Pair<String, String>>()
        val enqueued = mutableListOf<String>()
        val updatedCategories = mutableListOf<Triple<List<String>, String?, Boolean>>()
        val clearedCategories = mutableListOf<String>()

        override fun syncVaultedPathToQueue(
            photoId: String,
            newFilePath: String,
            dateAdded: Long,
            photoTitle: String?,
            originalFileName: String?
        ): Boolean {
            syncedPaths.add(photoId to newFilePath)
            return true
        }

        override fun migratePhotoRecords(
            oldPhotoId: String,
            newPhotoId: String,
            newFilePath: String,
            dateAdded: Long,
            scrubbedText: String?,
            detectedIntent: String?,
            eventTitle: String?,
            eventDateMillis: Long?,
            targetCategoryId: String?,
            eventDescription: String?,
            photoTitle: String?,
            originalFileName: String?
        ) {
            migrated.add(oldPhotoId to newPhotoId)
        }

        override fun enqueueScreenshot(
            photoId: String,
            filePath: String,
            dateAdded: Long,
            isLiveCapture: Boolean,
            photoTitle: String?,
            originalFileName: String?
        ): Boolean {
            enqueued.add(photoId)
            return true
        }

        override fun updatePhotosCategoryInQueue(
            photoIds: Collection<String>,
            targetCategoryId: String?,
            lockCategory: Boolean
        ) {
            updatedCategories.add(Triple(photoIds.toList(), targetCategoryId, lockCategory))
        }

        override fun clearCategoryInQueue(categoryId: String) {
            clearedCategories.add(categoryId)
        }
    }

    private class FakeStorageCleaner : PhotoStorageCleanerPort {
        val deletedPhysicalPaths = mutableListOf<String>()
        val purgedIds = mutableListOf<String>()

        override suspend fun deletePhysicalFile(filePath: String): Boolean {
            deletedPhysicalPaths.add(filePath)
            return true
        }

        override fun purgePhotoData(photoId: String) {
            purgedIds.add(photoId)
        }
    }

    @Test
    fun testToggleFavoriteAndDeletePhotoUseCases() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = PhotoRepository(InMemoryPersistenceDriver(), scope)
        testScheduler.advanceUntilIdle()

        val photoPrivate = repo.addPhoto("a.jpg.enc", "/files/photos/a.jpg.enc", "Private", isScreenshot = true, dateAdded = 1000L)
        val photoPublic = repo.addPhoto("b.jpg", "content://media/external/images/media/2", "Public", isScreenshot = true, dateAdded = 2000L)
        testScheduler.advanceUntilIdle()

        val toggleFavorite = ToggleFavoriteUseCase(repo)
        assertTrue(toggleFavorite(photoPrivate.id))
        assertFalse(toggleFavorite(photoPrivate.id))

        val cleaner = FakeStorageCleaner()
        val deletePhoto = DeletePhotoUseCase(repo, cleaner)

        deletePhoto(photoPrivate)
        deletePhoto(photoPublic)
        testScheduler.advanceUntilIdle()

        assertEquals(listOf("/files/photos/a.jpg.enc"), cleaner.deletedPhysicalPaths)
        assertEquals(listOf(photoPrivate.id, photoPublic.id), cleaner.purgedIds)
        assertTrue(repo.photos.value.isEmpty())
    }

    @Test
    fun testScanDevicePhotosUseCaseAutoVaultsEligibleScreenshots() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = PhotoRepository(InMemoryPersistenceDriver(), scope)
        testScheduler.advanceUntilIdle()

        val scanned = Photo(
            id = "device_1",
            fileName = "Screenshot_1.png",
            filePath = "content://media/external/images/media/1",
            title = "Screenshot_1",
            folderId = "Screenshots",
            dateAdded = 10_000L,
            isScreenshot = true
        )
        val scanner = object : MediaScannerPort {
            override suspend fun scanDeviceImages(): DeviceScanOutput = DeviceScanOutput(
                photos = listOf(scanned),
                folders = listOf(Folder("folder_screenshots", "Ảnh chụp màn hình", createdAt = 1000L)),
                physicalPaths = mapOf("device_1" to "/sdcard/Pictures/Screenshots/Screenshot_1.png")
            )
        }
        val vaultPort = FakeVaultPort(enabled = true)
        val queuePort = FakeQueueSyncPort()
        val useCase = ScanDevicePhotosUseCase(scanner, repo, vaultPort, queuePort)

        val output = useCase()
        testScheduler.advanceUntilIdle()

        assertEquals(1, output.photos.size)
        assertTrue(output.photos.first().filePath.endsWith(".enc"))
        assertEquals(1, queuePort.syncedPaths.size)
        assertEquals(1, vaultPort.evictionBeginCount)
        assertEquals(1, vaultPort.evictionEndCount)
        assertTrue(repo.photos.value.first().filePath.endsWith(".enc"))
    }

    @Test
    fun testVaultPhotoUseCaseVaultSingleRestoreSingleAndRestoreAll() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = PhotoRepository(InMemoryPersistenceDriver(), scope)
        testScheduler.advanceUntilIdle()

        val publicPhoto = repo.addPhoto(
            fileName = "Screenshot_pay.png",
            filePath = "content://media/external/images/media/50",
            title = "Pay",
            isScreenshot = true,
            dateAdded = 5000L
        )
        testScheduler.advanceUntilIdle()

        val vaultPort = FakeVaultPort(enabled = false)
        val queuePort = FakeQueueSyncPort()
        val useCase = VaultPhotoUseCase(vaultPort, queuePort, repo)

        val vaulted = useCase.vaultPhoto(repo.photos.value.first())
        testScheduler.advanceUntilIdle()
        assertTrue(vaulted.isSuccess)
        assertTrue(vaultPort.isVaultEnabled())
        assertTrue(repo.photos.value.first().filePath.endsWith(".enc"))

        val singleRestore = useCase.restorePhoto(repo.photos.value.first())
        testScheduler.advanceUntilIdle()
        assertTrue(singleRestore.isSuccess)
        val restoredPhoto = repo.photos.value.first()
        assertTrue(restoredPhoto.filePath.startsWith("content://"))
        assertFalse(vaultPort.isVaultEnabled())

        // Re-vault and test restoreAllPhotos
        useCase.vaultPhoto(restoredPhoto)
        testScheduler.advanceUntilIdle()
        val progressUpdates = mutableListOf<Pair<Int, Int>>()
        val allResult = useCase.restoreAllPhotos { cur, total -> progressUpdates.add(cur to total) }
        testScheduler.advanceUntilIdle()
        assertTrue(allResult.isSuccess)
        assertEquals(1, allResult.getOrThrow().successCount)
        assertEquals(0, allResult.getOrThrow().failedCount)
        assertFalse(allResult.getOrThrow().vaultEnabled)
        assertTrue(progressUpdates.contains(1 to 1))
        assertFalse(publicPhoto.id == repo.photos.value.first().id)
    }

    @Test
    fun testCategoryAndSearchAndAgingUseCases() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = PhotoRepository(InMemoryPersistenceDriver(), scope)
        testScheduler.advanceUntilIdle()

        val createCat = CreateCategoryUseCase(repo)
        val queuePort = FakeQueueSyncPort()
        val deleteCat = DeleteCategoryUseCase(repo, queueSyncPort = queuePort)

        // Free tier cannot create custom category
        assertNull(createCat("Hóa đơn", timestampMillis = 1000L))
        repo.toggleUserTier(true)
        val created = createCat("Hóa đơn", timestampMillis = 2000L)
        testScheduler.advanceUntilIdle()
        assertNotNull(created)

        val photo = repo.addPhoto(
            fileName = "bill.png",
            filePath = "/p/bill.png",
            title = "Tiền điện",
            isScreenshot = true,
            dateAdded = 1_000_000L
        )
        testScheduler.advanceUntilIdle()

        val indexedCalls = mutableListOf<Pair<String, String>>()
        var reindexCount = 0
        val searchPort = object : SemanticSearchPort {
            override suspend fun search(query: String): SearchOutput =
                SearchOutput(matchingIds = setOf(photo.id), dateRange = null, semanticMatchScores = mapOf(photo.id to 0.95f))
            override suspend fun ensureVectorsIndexed(forceReindex: Boolean) { reindexCount++ }
        }
        val retroPort = object : RetroactiveCategorizerPort {
            override suspend fun findMatchingPhotosForCategory(category: Category, photos: List<Photo>): List<String> =
                listOf(photo.id)
        }
        val ftsPort = object : FtsIndexPort {
            override fun indexPhotoFts(
                photoId: String,
                title: String,
                scrubbedText: String,
                intent: String,
                categoryNames: String,
                semanticTags: String
            ) {
                indexedCalls.add(photoId to categoryNames)
            }
        }

        val retroUseCase = RetroactiveCategoryUseCase(retroPort, searchPort, ftsPort, repo, queuePort)
        val matched = retroUseCase.scanForCategory(created, forceReindex = true)
        assertEquals(listOf(photo.id), matched)
        val applied = retroUseCase.applyCategory(matched, created)
        testScheduler.advanceUntilIdle()
        assertEquals(1, applied)
        assertEquals(listOf(photo.id to "Hóa đơn"), indexedCalls)
        assertEquals(listOf(Triple<List<String>, String?, Boolean>(listOf(photo.id), created.id, true)), queuePort.updatedCategories)
        assertTrue(reindexCount >= 2)

        val searchUseCase = SearchPhotosUseCase(searchPort, repo)
        val searchOut = searchUseCase("điện")
        testScheduler.advanceUntilIdle()
        assertEquals(0.95f, searchOut.semanticMatchScores[photo.id])
        assertEquals(1, repo.filteredPhotos.value.size)

        searchUseCase("")
        testScheduler.advanceUntilIdle()
        assertEquals("", repo.currentFilter.value.searchQuery)

        // Aging cleanup
        val cleaner = FakeStorageCleaner()
        val monitor = object : AgingMonitorPort {
            override suspend fun checkAgingAndNotify(force: Boolean): Triple<Long, Int, Long> = Triple(999L, 1, 512L)
            override fun getLastCheckedInfo(): Triple<Long, Int, Long> = Triple(888L, 0, 0L)
        }
        val agingUseCase = AgingCleanupUseCase(repo, cleaner, monitor)
        agingUseCase.setCategoryRetentionRule(created.id, 7)
        val now = 1_000_000L + 10L * 86_400_000L
        val agingList = agingUseCase.getAgingScreenshots(daysOld = 30, nowMillis = now)
        assertEquals(1, agingList.size)
        assertEquals(Triple(999L, 1, 512L), agingUseCase.runAgingScanNow())
        agingUseCase.cleanAgingScreenshots(agingList)
        testScheduler.advanceUntilIdle()
        assertTrue(repo.photos.value.isEmpty())

        assertTrue(deleteCat(created.id))
        assertEquals(listOf(created.id), queuePort.clearedCategories)
    }

    @Test
    fun testAgingCleanupUseCaseEnforcesFreeVsProAndCatchUpScan() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = PhotoRepository(InMemoryPersistenceDriver(), scope)
        testScheduler.advanceUntilIdle()

        val dayMs = 86_400_000L
        val now = 2_000_000_000_000L

        repo.addPhoto(
            fileName = "Screenshot_10d.png",
            filePath = "/screenshots/10d.png",
            title = "10d",
            isScreenshot = true,
            dateAdded = now - 10L * dayMs
        )
        val old35d = repo.addPhoto(
            fileName = "Screenshot_35d.png",
            filePath = "/screenshots/35d.png",
            title = "35d",
            isScreenshot = true,
            dateAdded = now - 35L * dayMs
        )
        testScheduler.advanceUntilIdle()

        val cleaner = FakeStorageCleaner()
        val monitor = object : AgingMonitorPort {
            override suspend fun checkAgingAndNotify(force: Boolean): Triple<Long, Int, Long> = Triple(now, 1, 100L)
            override suspend fun checkAgingIfDue(): Triple<Long, Int, Long> = Triple(now, 1, 100L)
            override fun getLastCheckedInfo(): Triple<Long, Int, Long> = Triple(now, 1, 100L)
        }
        val useCase = AgingCleanupUseCase(repo, cleaner, monitor)

        // Free tier: active with 30-day default, cannot edit to 7 days
        assertFalse(useCase.setDefaultRetentionDays(7))
        val freeAging = useCase.getAgingScreenshots(nowMillis = now)
        assertEquals(listOf(old35d.id), freeAging.map { it.id })
        assertEquals(Triple(now, 1, 100L), useCase.runCatchUpScanIfDue())

        // Pro tier: can edit default retention to 7 days
        repo.toggleUserTier(true)
        testScheduler.advanceUntilIdle()
        assertTrue(useCase.setDefaultRetentionDays(7))
        testScheduler.advanceUntilIdle()
        val proAging = useCase.getAgingScreenshots(nowMillis = now)
        assertEquals(2, proAging.size)
    }

    @Test
    fun testImportPhotosUseCaseUsesCloudWhenQuotaAvailableAndFallsBackWhenExhausted() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = PhotoRepository(InMemoryPersistenceDriver(), scope, isEarlyAccessUnlimited = false)
        testScheduler.advanceUntilIdle()

        var cloudCalls = 0
        var localCalls = 0
        val importPort = object : PhotoImportPort {
            override suspend fun saveImageFromUriString(uriString: String): ImportedFileResult =
                ImportedFileResult("img.jpg.enc", "/vault/img.jpg.enc", 1024L)
            override fun inferInitialCategories(targetFolderId: String?, title: String): Set<String> = emptySet()
            override fun isJunkOrMeme(photo: Photo): Boolean = false
            override suspend fun processWithCloud(photo: Photo, targetFolderId: String?) { cloudCalls++ }
            override suspend fun processOnDevice(photo: Photo, targetFolderId: String?, targetCategoryIds: Set<String>) { localCalls++ }
        }
        val queuePort = FakeQueueSyncPort()
        val importUseCase = ImportPhotosUseCase(repo, importPort, queuePort)

        importUseCase(listOf("content://img/1"), null, emptySet(), 1762000000000L)
        testScheduler.advanceUntilIdle()
        assertEquals(1, cloudCalls)
        assertEquals(0, localCalls)
        assertEquals(1, queuePort.enqueued.size)

        // Exhaust free quota (50 scans)
        repeat(49) { repo.incrementQuotaUsage(1762000000000L) }
        importUseCase(listOf("content://img/2"), null, emptySet(), 1762000001000L)
        testScheduler.advanceUntilIdle()
        assertEquals(1, cloudCalls)
        assertEquals(1, localCalls)
    }

    @Test
    fun testPhotoDetailsScanCardsCategoryRenameAndSettingsUseCases() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = PhotoRepository(InMemoryPersistenceDriver(), scope)
        testScheduler.advanceUntilIdle()

        repo.toggleUserTier(true)
        val cat = CreateCategoryUseCase(repo)("Cũ", timestampMillis = 1000L)!!
        val photo = repo.addPhoto(
            fileName = "receipt.png",
            filePath = "/p/receipt.png",
            title = "Bill",
            categoryIds = setOf(cat.id),
            isScreenshot = true,
            dateAdded = 2_000_000L
        )
        testScheduler.advanceUntilIdle()

        var ftsTitle = ""
        val ftsPort = object : FtsIndexPort {
            override fun indexPhotoFts(
                photoId: String,
                title: String,
                scrubbedText: String,
                intent: String,
                categoryNames: String,
                semanticTags: String
            ) {
                ftsTitle = "$title|$categoryNames"
            }
        }
        val queuePort = FakeQueueSyncPort()
        val updateDetails = UpdatePhotoDetailsUseCase(repo, ftsPort, queuePort)
        val updated = updateDetails(photo.id, "Hóa đơn mới", "Chi tiết", photo.folderId, setOf("cat_tobuy"), isFavorite = true)
        testScheduler.advanceUntilIdle()
        assertNotNull(updated)
        assertEquals("Hóa đơn mới|Cần mua & Chi tiêu", ftsTitle)
        assertTrue(updated.isFavorite)
        assertEquals(listOf(Triple<List<String>, String?, Boolean>(listOf(photo.id), "cat_tobuy", true)), queuePort.updatedCategories)

        val processingPort = object : PhotoProcessingPort {
            override suspend fun scanPhotoWithCloud(photo: Photo, targetFolderId: String?) {
                repo.updatePhotoAiMetadata(
                    photoId = photo.id,
                    isScreenshot = true,
                    piiScrubbedText = "Scanned text",
                    detectedIntent = "EVENT",
                    suggestedEventTitle = "Meeting",
                    isCloudEnriched = true
                )
            }
        }
        val scanned = ScanSinglePhotoUseCase(repo, processingPort)(photo.id)
        testScheduler.advanceUntilIdle()
        assertNotNull(scanned)
        assertTrue(scanned.isCloudEnriched)

        var reindexCount = 0
        val searchPort = object : SemanticSearchPort {
            override suspend fun search(query: String): SearchOutput = SearchOutput(null, null, emptyMap())
            override suspend fun ensureVectorsIndexed(forceReindex: Boolean) {
                if (forceReindex) reindexCount++
            }
        }
        val renamed = RenameCategoryUseCase(repo, searchPort)(cat.id, "Mới", "#10B981")
        testScheduler.advanceUntilIdle()
        assertNotNull(renamed)
        assertEquals("Mới", renamed.name)
        assertEquals(1, reindexCount)

        assertTrue(DeleteCategoryUseCase(repo, searchPort).deleteAndReindex(cat.id))
        assertEquals(2, reindexCount)

        MarkReminderCreatedUseCase(repo)(photo.id)
        assertTrue(repo.photos.value.first { it.id == photo.id }.hasReminderCreated)

        val widgetUpdates = mutableListOf<Boolean>()
        val widgetPort = object : WidgetPort {
            override fun cacheIsProAndUpdate(isPro: Boolean) { widgetUpdates.add(isPro) }
            override fun updateAll() {}
        }
        repo.setSearchQuery("hóa đơn")
        testScheduler.advanceUntilIdle()
        val returnedQuery = ToggleUserTierUseCase(repo, widgetPort)(false)
        assertFalse(repo.accountTier.value.isPro)
        assertEquals(listOf(false), widgetUpdates)
        assertEquals("hóa đơn", returnedQuery)

        val cardUpdates = MutableSharedFlow<List<String>>(extraBufferCapacity = 2)
        val card1 = ActionCard(id = "c1", photoId = photo.id, type = ActionCardType.PAYMENT, title = "Pay")
        val actionCardPort = object : ActionCardPort {
            override fun getActionCardsForPhoto(photoId: String): List<ActionCard> = listOf(card1)
            override fun getPhotoIdsByActionCardType(type: ActionCardType): Set<String> = setOf(photo.id)
            override suspend fun reextractCardsIfNeeded(photo: Photo): List<ActionCard>? = null
            override fun observeCardUpdates(): Flow<List<String>> = cardUpdates
        }
        val cardsUseCase = ActionCardsUseCase(actionCardPort, repo)
        assertEquals(setOf(photo.id), cardsUseCase.getPhotoIdsByType(ActionCardType.PAYMENT))
        val emissions = cardsUseCase.observeActionCards(photo.id).take(1).toList()
        assertEquals(listOf(listOf(card1)), emissions)
    }

    @Test
    fun testDeletePhotoUseCaseConsentAndFinalizeFlow() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = PhotoRepository(InMemoryPersistenceDriver(), scope)
        testScheduler.advanceUntilIdle()

        val publicPhoto1 = Photo(
            id = "device_10",
            fileName = "Screenshot_10.png",
            filePath = "content://media/external/images/media/10",
            title = "Screen 10",
            folderId = "folder_screenshots",
            dateAdded = 1000L,
            isScreenshot = true
        )
        val publicMissing = Photo(
            id = "device_11",
            fileName = "Screenshot_11.png",
            filePath = "content://media/external/images/media/11",
            title = "Screen 11",
            folderId = "folder_screenshots",
            dateAdded = 2000L,
            isScreenshot = true
        )
        repo.syncDevicePhotos(listOf(publicPhoto1, publicMissing), emptyList())
        val privatePhoto = repo.addPhoto(
            fileName = "vault.png.enc",
            filePath = "/files/photos/vault.png.enc",
            title = "Vault",
            isScreenshot = true,
            dateAdded = 3000L
        )
        testScheduler.advanceUntilIdle()

        val deletedLocal = mutableListOf<String>()
        val purgedIds = mutableListOf<String>()
        var changeStarted = 0
        var changeEnded = 0
        val consentCleaner = object : PhotoStorageCleanerPort {
            override suspend fun deletePhysicalFile(filePath: String): Boolean {
                deletedLocal.add(filePath)
                return true
            }

            override fun purgePhotoData(photoId: String) {
                purgedIds.add(photoId)
            }

            override suspend fun requiresPlatformDeleteConsent(uriStrings: List<String>): Boolean = true

            override suspend fun deleteMediaStoreItems(uriStrings: List<String>): MediaStoreDeleteResult {
                return MediaStoreDeleteResult(
                    missingUris = uriStrings.filter { it.endsWith("/11") },
                    consentRequiredUris = uriStrings.filter { it.endsWith("/10") }
                )
            }

            override fun beginInternalMediaChange() { changeStarted++ }
            override fun endInternalMediaChange() { changeEnded++ }
        }

        val deleteUseCase = DeletePhotoUseCase(repo, consentCleaner)
        val targets = listOf(publicPhoto1, publicMissing, privatePhoto)
        assertTrue(deleteUseCase.requiresPlatformConsent(targets))

        val outcome = deleteUseCase.deletePhotos(targets)
        testScheduler.advanceUntilIdle()

        assertTrue(outcome is DeletePhotosOutcome.RequiresPlatformConsent)
        assertEquals(listOf("content://media/external/images/media/10"), outcome.consentUris)
        // Already-missing URI (device_11) is finalized immediately; pending publicPhoto1 & privatePhoto remain untouched until consent!
        assertEquals(listOf("device_11"), purgedIds)
        assertTrue(deletedLocal.isEmpty())
        assertEquals(2, repo.photos.value.size)

        val finalizedCount = deleteUseCase.finalizeDeletion(outcome.pendingPhotos)
        testScheduler.advanceUntilIdle()
        assertEquals(2, finalizedCount)
        assertEquals(listOf("/files/photos/vault.png.enc"), deletedLocal)
        assertTrue(repo.photos.value.isEmpty())
        assertEquals(1, changeStarted)
        assertEquals(1, changeEnded)
    }

    @Test
    fun testScanDevicePhotosPurgesExternallyDeletedAndHandlesZeroRemainingPhotos() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = PhotoRepository(InMemoryPersistenceDriver(), scope)
        testScheduler.advanceUntilIdle()

        val devicePhoto = Photo(
            id = "device_77",
            fileName = "Screenshot_77.png",
            filePath = "content://media/external/images/media/77",
            title = "Screen 77",
            folderId = "Screenshots",
            dateAdded = 10_000L,
            isScreenshot = true
        )
        val manualPhoto = repo.addPhoto(
            fileName = "imported.jpg.enc",
            filePath = "/files/photos/imported.jpg.enc",
            title = "Imported",
            isScreenshot = true,
            dateAdded = 5_000L
        )
        repo.syncDevicePhotos(listOf(devicePhoto), emptyList())
        testScheduler.advanceUntilIdle()
        assertEquals(2, repo.photos.value.size)

        var currentOutput = DeviceScanOutput(photos = emptyList(), folders = emptyList(), scanSucceeded = false)
        val scanner = object : MediaScannerPort {
            override suspend fun scanDeviceImages(): DeviceScanOutput = currentOutput
        }
        val cleaner = FakeStorageCleaner()
        val scanUseCase = ScanDevicePhotosUseCase(
            mediaScanner = scanner,
            repository = repo,
            vaultPort = FakeVaultPort(enabled = false),
            queueSyncPort = FakeQueueSyncPort(),
            storageCleaner = cleaner
        )

        // Failed scan must NOT wipe existing device photos
        scanUseCase()
        testScheduler.advanceUntilIdle()
        assertEquals(2, repo.photos.value.size)
        assertTrue(cleaner.purgedIds.isEmpty())

        // Succeeded empty scan (user deleted the last screenshot externally) MUST remove devicePhoto & purge SQLite, preserving manual import
        currentOutput = DeviceScanOutput(photos = emptyList(), folders = emptyList(), scanSucceeded = true)
        scanUseCase()
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(manualPhoto.id), repo.photos.value.map { it.id })
        assertEquals(listOf("device_77"), cleaner.purgedIds)
    }

    @Test
    fun testBatchEditAndBatchVaultPhotosUseCases() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = PhotoRepository(InMemoryPersistenceDriver(), scope)
        testScheduler.advanceUntilIdle()

        val p1 = Photo(
            id = "device_1",
            fileName = "S1.png",
            filePath = "content://media/external/images/media/1",
            title = "S1",
            folderId = "folder_screenshots",
            dateAdded = 1000L,
            isScreenshot = true
        )
        val p2 = Photo(
            id = "device_2",
            fileName = "S2.png",
            filePath = "content://media/external/images/media/2",
            title = "S2",
            folderId = "folder_screenshots",
            dateAdded = 2000L,
            isScreenshot = true
        )
        repo.syncDevicePhotos(listOf(p1, p2), emptyList())
        testScheduler.advanceUntilIdle()

        val ftsIndexed = mutableListOf<String>()
        val ftsPort = object : FtsIndexPort {
            override fun indexPhotoFts(
                photoId: String,
                title: String,
                scrubbedText: String,
                intent: String,
                categoryNames: String,
                semanticTags: String
            ) {
                ftsIndexed.add("$photoId:$categoryNames")
            }
        }
        val queuePort = FakeQueueSyncPort()
        val batchEdit = BatchEditPhotosUseCase(repo, ftsPort, queuePort)

        assertEquals(2, batchEdit.setFavorite(listOf(p1.id, p2.id), true))
        testScheduler.advanceUntilIdle()
        assertTrue(repo.photos.value.all { it.isFavorite })

        assertEquals(2, batchEdit.assignCategory(listOf(p1.id, p2.id), "cat_tobuy"))
        testScheduler.advanceUntilIdle()
        assertTrue(repo.photos.value.all { "cat_tobuy" in it.categoryIds })
        assertEquals(2, ftsIndexed.size)

        assertEquals(1, batchEdit.removeCategory(listOf(p1.id), "cat_tobuy"))
        testScheduler.advanceUntilIdle()
        assertFalse("cat_tobuy" in repo.photos.value.first { it.id == p1.id }.categoryIds)
        assertTrue("cat_tobuy" in repo.photos.value.first { it.id == p2.id }.categoryIds)

        val vaultPort = FakeVaultPort(enabled = false, allFilesAccess = true)
        val vaultUseCase = VaultPhotoUseCase(vaultPort, queuePort, repo)
        val batchVaultRes = vaultUseCase.vaultPhotos(repo.photos.value).getOrThrow()
        testScheduler.advanceUntilIdle()
        assertEquals(2, batchVaultRes.successCount)
        assertTrue(vaultPort.isVaultEnabled())
        assertTrue(repo.photos.value.all { it.filePath.endsWith(".enc") })
    }
}
