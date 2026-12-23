package io.github.red060324.kirastream.music.domain

import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.StorageDomainRegistration

val MusicDomainId: DomainId = DomainId("music")

val MusicStorageRegistration: StorageDomainRegistration = StorageDomainRegistration(
    domainId = MusicDomainId,
    displayName = "音乐",
)
