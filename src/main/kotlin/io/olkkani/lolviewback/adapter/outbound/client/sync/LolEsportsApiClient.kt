package io.olkkani.lolviewback.adapter.outbound.client.sync

import io.olkkani.lolviewback.adapter.config.LolApiProperties
import io.olkkani.lolviewback.adapter.outbound.client.ProviderEndpointResolver
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.MatchApiResponse
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.MatchApiResponseWrapper
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.MatchScheduleEvent
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.MatchSetApiResponse
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.MatchSetApiResponseWrapper
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.TournamentApiResponse
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.TournamentApiResponseWrapper
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.EndpointKind
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Provider
import io.olkkani.lolviewback.application.outbound.LolApiClientPort
import io.olkkani.lolviewback.application.outbound.ProviderExternalId
import kotlinx.coroutines.reactor.awaitSingle
import org.springframework.http.client.reactive.ReactorClientHttpConnector
import org.springframework.stereotype.Component
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.WebClientRequestException
import reactor.netty.http.client.HttpClient
import reactor.netty.resources.ConnectionProvider
import reactor.util.retry.Retry
import java.time.Duration

private val RETRY_SPEC: Retry =
    Retry
        .backoff(2, Duration.ofMillis(200))
        .filter { it is WebClientRequestException }

/**
 * WebClient-based client for esports-api.lolesports.com's tournament/schedule endpoints.
 *
 * Request URLs come from `provider_endpoints` through [ProviderEndpointResolver].
 */
@Component
class LolEsportsApiClient(
    private val properties: LolApiProperties,
    private val endpointResolver: ProviderEndpointResolver,
    webClientBuilder: WebClient.Builder,
) : LolApiClientPort {
    private val connectionProvider =
        ConnectionProvider
            .builder("lol-esports-api")
            .maxIdleTime(Duration.ofSeconds(20))
            .maxLifeTime(Duration.ofMinutes(5))
            .evictInBackground(Duration.ofSeconds(30))
            .build()
    private val httpClient = HttpClient.create(connectionProvider).responseTimeout(Duration.ofSeconds(10))
    private val webClient = webClientBuilder.clientConnector(ReactorClientHttpConnector(httpClient)).build()

    private fun endpoint(
        kind: EndpointKind,
        param: Pair<String, String>,
    ) = endpointResolver.resolve(Provider.LOLESPORTS, kind, mapOf(param))

    override suspend fun fetchTournaments(leagueId: ProviderExternalId): List<TournamentApiResponse> {
        val wrapper =
            webClient
                .get()
                .uri(endpoint(EndpointKind.TOURNAMENT, "leagueId" to leagueId.value))
                .header("x-api-key", properties.key)
                .retrieve()
                .bodyToMono(TournamentApiResponseWrapper::class.java)
                .retryWhen(RETRY_SPEC)
                .awaitSingle()
        return wrapper.data.leagues.flatMap { it.tournaments }
    }

    override suspend fun fetchMatchesForLeague(leagueId: ProviderExternalId): List<MatchApiResponse> {
        val wrapper =
            webClient
                .get()
                .uri(endpoint(EndpointKind.MATCH, "leagueId" to leagueId.value))
                .header("x-api-key", properties.key)
                .retrieve()
                .bodyToMono(MatchApiResponseWrapper::class.java)
                .retryWhen(RETRY_SPEC)
                .awaitSingle()
        return wrapper.data.schedule.events
            .map { MatchApiResponse.from(it) }
    }

    /**
     * esports-api does not expose a verified separate matchId-detail endpoint (Task 2's
     * spike only exercised the League-wide `getTournamentsForLeague`/`getSchedule`
     * endpoints, and did not test a per-match detail URL). Rather than guess at an
     * unverified endpoint pattern, this reuses [fetchMatchesForLeague] and filters by
     * [matchApiId] client-side. Returns null when not found — "not found" is a valid
     * outcome here, not an error.
     */
    override suspend fun fetchMatchDetail(
        matchApiId: String,
        leagueId: ProviderExternalId,
    ): MatchApiResponse? =
        fetchMatchesForLeague(leagueId)
            .find { it.apiId == matchApiId }

    override suspend fun fetchMatches(leagueId: ProviderExternalId): List<MatchScheduleEvent> {
        val wrapper =
            webClient
                .get()
                .uri(endpoint(EndpointKind.MATCH, "leagueId" to leagueId.value))
                .header("x-api-key", properties.key)
                .retrieve()
                .bodyToMono(MatchApiResponseWrapper::class.java)
                .retryWhen(RETRY_SPEC)
                .awaitSingle()
        return wrapper.data.schedule.events
    }

    override suspend fun fetchMatchSet(matchApiId: String): MatchSetApiResponse? {
        val wrapper =
            webClient
                .get()
                .uri(endpoint(EndpointKind.SETS, "matchId" to matchApiId))
                .header("x-api-key", properties.key)
                .retrieve()
                .bodyToMono(MatchSetApiResponseWrapper::class.java)
                .retryWhen(RETRY_SPEC)
                .awaitSingle()
        return wrapper.data.event
    }
}
