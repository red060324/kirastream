package io.github.red060324.kirastream.core.domain

import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.model.ProtectedStorageTierException
import io.github.red060324.kirastream.core.domain.model.StorageDomainRegistration
import io.github.red060324.kirastream.core.domain.model.StorageTier
import io.github.red060324.kirastream.core.domain.model.StreamCacheQuotaPresets
import io.github.red060324.kirastream.core.domain.policy.DownloadStatePolicy
import io.github.red060324.kirastream.core.domain.port.InMemoryMediaFocusCoordinator
import io.github.red060324.kirastream.core.domain.port.requireTemporaryStorageTier
import io.github.red060324.kirastream.data.remote.KtorApiJson
import kotlinx.serialization.encodeToString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DomainCoreContractsTest {

    @Test
    fun domainIdValidatesSafeOpenIdentifiers() {
        assertEquals("alpha", DomainId("alpha").value)
        assertEquals("beta_2", DomainId("beta_2").value)

        listOf("", "../alpha", "Alpha", "alpha beta", "alpha-1", "alpha/beta").forEach { bad ->
            assertFailsWith<IllegalArgumentException> {
                DomainId(bad)
            }
        }
    }

    @Test
    fun downloadStatePolicyEnforcesCompleteTransitionMatrix() {
        assertTrue(DownloadStatePolicy.canTransition(DownloadState.QUEUED, DownloadState.RESOLVING))
        assertTrue(DownloadStatePolicy.canTransition(DownloadState.QUEUED, DownloadState.PAUSED))
        assertTrue(DownloadStatePolicy.canTransition(DownloadState.QUEUED, DownloadState.FAILED))

        assertTrue(DownloadStatePolicy.canTransition(DownloadState.RESOLVING, DownloadState.DOWNLOADING))
        assertTrue(DownloadStatePolicy.canTransition(DownloadState.RESOLVING, DownloadState.QUEUED))
        assertTrue(DownloadStatePolicy.canTransition(DownloadState.RESOLVING, DownloadState.PAUSED))
        assertTrue(DownloadStatePolicy.canTransition(DownloadState.RESOLVING, DownloadState.FAILED))

        assertTrue(DownloadStatePolicy.canTransition(DownloadState.DOWNLOADING, DownloadState.PAUSED))
        assertTrue(DownloadStatePolicy.canTransition(DownloadState.DOWNLOADING, DownloadState.COMPLETED))
        assertTrue(DownloadStatePolicy.canTransition(DownloadState.DOWNLOADING, DownloadState.FAILED))

        assertTrue(DownloadStatePolicy.canTransition(DownloadState.PAUSED, DownloadState.QUEUED))
        assertTrue(DownloadStatePolicy.canTransition(DownloadState.PAUSED, DownloadState.RESOLVING))
        assertTrue(DownloadStatePolicy.canTransition(DownloadState.PAUSED, DownloadState.DOWNLOADING))
        assertTrue(DownloadStatePolicy.canTransition(DownloadState.PAUSED, DownloadState.FAILED))

        assertTrue(DownloadStatePolicy.canTransition(DownloadState.FAILED, DownloadState.QUEUED))

        // Forbidden transitions
        assertFalse(DownloadStatePolicy.canTransition(DownloadState.QUEUED, DownloadState.COMPLETED))
        assertFalse(DownloadStatePolicy.canTransition(DownloadState.FAILED, DownloadState.COMPLETED))
        assertFalse(DownloadStatePolicy.canTransition(DownloadState.FAILED, DownloadState.DOWNLOADING))
        DownloadState.entries.forEach { target ->
            assertFalse(DownloadStatePolicy.canTransition(DownloadState.COMPLETED, target))
        }
    }

    @Test
    fun storageTierGuardRejectsProtectedTiers() {
        assertFailsWith<ProtectedStorageTierException> {
            requireTemporaryStorageTier(StorageTier.USER_LIBRARY)
        }
        assertFailsWith<ProtectedStorageTierException> {
            requireTemporaryStorageTier(StorageTier.OFFLINE_MEDIA)
        }
        requireTemporaryStorageTier(StorageTier.STREAM_CACHE)
        requireTemporaryStorageTier(StorageTier.META_COVER_CACHE)
    }

    @Test
    fun streamCacheQuotaPresetsMapExactBytesAndOpenKeys() {
        val alpha = DomainId("alpha")
        assertEquals("stream_cache_quota_alpha", StreamCacheQuotaPresets.preferenceKey(alpha))
        assertEquals(128L * 1024 * 1024, StreamCacheQuotaPresets.MB_128)
        assertEquals(256L * 1024 * 1024, StreamCacheQuotaPresets.MB_256)
        assertEquals(512L * 1024 * 1024, StreamCacheQuotaPresets.MB_512)
        assertEquals(1024L * 1024 * 1024, StreamCacheQuotaPresets.GB_1)
        assertEquals(StreamCacheQuotaPresets.MB_256, StreamCacheQuotaPresets.clampToValidBytes(0L))
        assertEquals(StreamCacheQuotaPresets.MB_512, StreamCacheQuotaPresets.clampToValidBytes(StreamCacheQuotaPresets.MB_512))
    }

    @Test
    fun mediaFocusCoordinatorIgnoresNonOwnerRelease() {
        val coordinator = InMemoryMediaFocusCoordinator()
        assertFalse(coordinator.isExclusiveForegroundActive.value)
        assertNull(coordinator.activeOwnerId.value)

        coordinator.requestExclusiveForeground("player_alpha")
        assertTrue(coordinator.isExclusiveForegroundActive.value)
        assertEquals("player_alpha", coordinator.activeOwnerId.value)

        assertFalse(coordinator.release("other"))
        assertTrue(coordinator.isExclusiveForegroundActive.value)
        assertEquals("player_alpha", coordinator.activeOwnerId.value)

        assertTrue(coordinator.release("player_alpha"))
        assertFalse(coordinator.isExclusiveForegroundActive.value)
        assertNull(coordinator.activeOwnerId.value)
    }

    @Test
    fun serializableCoreModelsRoundTripViaKtorApiJson() {
        val reg = StorageDomainRegistration(DomainId("alpha"), "Alpha")
        val item = OfflineDownloadItem(
            id = "alpha:grp1:ep1",
            domainId = DomainId("alpha"),
            groupId = "grp1",
            groupTitle = "Group One",
            itemKey = "ep1",
            title = "Episode 1",
            state = DownloadState.DOWNLOADING,
            downloadedBytes = 500L,
            totalBytes = 1000L,
            localRef = "ref-payload",
        )
        val decodedReg = KtorApiJson.decodeFromString<StorageDomainRegistration>(KtorApiJson.encodeToString(reg))
        val decodedItem = KtorApiJson.decodeFromString<OfflineDownloadItem>(KtorApiJson.encodeToString(item))
        assertEquals(reg, decodedReg)
        assertEquals(item, decodedItem)
        assertEquals(0.5f, decodedItem.progressFraction)
    }
}
