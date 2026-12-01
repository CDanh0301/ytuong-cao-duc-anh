package com.example.test2.shared

import com.example.test2.shared.repository.InMemoryPersistenceDriver
import com.example.test2.shared.repository.PhotoRepository
import com.example.test2.shared.usecases.RuntimeConfigPort
import com.example.test2.shared.usecases.RuntimeTierConfig
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RuntimeConfigPortTest {

    @Test
    fun testRepositoryReactsToRuntimeConfigPortTierUpdates() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)
        val driver = InMemoryPersistenceDriver()

        val configState = MutableStateFlow(
            RuntimeTierConfig(
                earlyAccessUnlimited = true,
                freeAiScansQuota = 50
            )
        )
        val port = object : RuntimeConfigPort {
            override val tierConfig: StateFlow<RuntimeTierConfig> = configState.asStateFlow()
        }

        val repo = PhotoRepository(
            persistenceDriver = driver,
            scope = scope,
            runtimeConfigPort = port
        )
        testScheduler.advanceUntilIdle()

        assertTrue(repo.accountTier.value.isQuotaUnlimited)
        assertEquals(50, repo.accountTier.value.aiScansQuota)
        assertTrue(repo.canUseAiScan(1_700_000_000_000L))

        // Simulate Remote Config turning off early access and reducing free quota to 1
        configState.value = RuntimeTierConfig(
            earlyAccessUnlimited = false,
            freeAiScansQuota = 1
        )
        testScheduler.advanceUntilIdle()

        assertFalse(repo.accountTier.value.isQuotaUnlimited)
        assertEquals(1, repo.accountTier.value.aiScansQuota)
        assertTrue(repo.incrementQuotaUsage(1_700_000_000_000L))
        assertFalse(repo.canUseAiScan(1_700_000_000_000L))
        assertFalse(repo.incrementQuotaUsage(1_700_000_000_000L))
    }
}
