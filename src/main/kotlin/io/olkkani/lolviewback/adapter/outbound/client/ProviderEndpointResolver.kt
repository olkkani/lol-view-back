package io.olkkani.lolviewback.adapter.outbound.client

import io.olkkani.lolviewback.adapter.outbound.persistence.ProviderEndpointRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.EndpointKind
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Provider
import org.springframework.stereotype.Component
import org.springframework.web.util.UriUtils
import java.net.URI

@Component
class ProviderEndpointResolver(
    private val repository: ProviderEndpointRepository,
) {
    /** Returns an already-encoded URI: pass it to `.uri(URI)`, as `.uri(String)` would encode it again. */
    fun resolve(
        provider: Provider,
        kind: EndpointKind,
        params: Map<String, String>,
    ): URI {
        val endpoint = checkNotNull(repository.findByProviderAndKind(provider, kind)) {
            "No provider endpoint for $provider $kind"
        }
        val url = params.entries.fold(endpoint.urlTemplate) { url, (name, value) ->
            url.replace("{$name}", UriUtils.encode(value, Charsets.UTF_8))
        }
        check('{' !in url) { "Unfilled placeholder in provider endpoint $provider $kind" }
        return URI.create(url)
    }
}
