package io.github.red060324.kirastream.domain.model

import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.StorageDomainRegistration
import io.github.red060324.kirastream.core.domain.model.StreamCacheQuotaPresets

val AnimeDomainId: DomainId = DomainId("anime")

val AnimeStorageRegistration: StorageDomainRegistration = StorageDomainRegistration(
    domainId = AnimeDomainId,
    displayName = "番剧",
    defaultStreamLimitBytes = StreamCacheQuotaPresets.DEFAULT_BYTES,
    defaultCoverLimitBytes = StorageDomainRegistration.DEFAULT_COVER_LIMIT_BYTES,
)
