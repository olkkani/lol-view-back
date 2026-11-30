package io.olkkani.lolviewback.adapter.outbound.persistence

import io.olkkani.lolviewback.adapter.outbound.persistence.entity.EndpointKind
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Provider
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.ProviderEndpoint
import org.springframework.data.jpa.repository.JpaRepository

interface ProviderEndpointRepository : JpaRepository<ProviderEndpoint, Long> {
    fun findByProviderAndKind(
        provider: Provider,
        kind: EndpointKind,
    ): ProviderEndpoint?
}
