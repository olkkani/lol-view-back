package io.olkkani.lolviewback.adapter.outbound.persistence.entity

import io.hypersistence.tsid.TSID
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table

enum class EndpointKind {
    TOURNAMENT,
    MATCH,
    SETS,
    BRACKETS,
    SCHEDULE_MONTH,
}

@Entity
@Table(name = "provider_endpoints")
class ProviderEndpoint(
    @Id
    var id: Long = TSID.Factory.getTsid().toLong(),
    @Enumerated(EnumType.STRING)
    var provider: Provider,
    @Enumerated(EnumType.STRING)
    var kind: EndpointKind,
    var urlTemplate: String,
)
