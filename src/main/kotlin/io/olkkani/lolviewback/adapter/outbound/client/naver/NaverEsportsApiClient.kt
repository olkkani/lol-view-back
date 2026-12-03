package io.olkkani.lolviewback.adapter.outbound.client.naver

import io.olkkani.lolviewback.adapter.config.NaverApiProperties
import io.olkkani.lolviewback.adapter.outbound.client.naver.dto.NaverSchedule
import io.olkkani.lolviewback.adapter.outbound.client.naver.dto.NaverScheduleResponse
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchState
import kotlinx.coroutines.reactor.awaitSingle
import org.springframework.http.client.reactive.ReactorClientHttpConnector
import org.springframework.stereotype.Component
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.WebClientRequestException
import reactor.netty.http.client.HttpClient
import reactor.netty.resources.ConnectionProvider
import reactor.util.retry.Retry
import java.time.Duration
import java.time.YearMonth

private const val SUCCESS_CODE = 200

private val RETRY_SPEC: Retry =
    Retry
        .backoff(2, Duration.ofMillis(200))
        .filter { it is WebClientRequestException }

fun naverMatchState(status: String): MatchState? =
    when (status) {
        "BEFORE" -> MatchState.UNSTARTED
        "RESULT" -> MatchState.COMPLETED
        else -> null
    }

/** Client for Naver esports' monthly schedule endpoint. */
@Component
class NaverEsportsApiClient(
    private val properties: NaverApiProperties,
    webClientBuilder: WebClient.Builder,
) {
    private val connectionProvider =
        ConnectionProvider
            .builder("naver-esports-api")
            .maxIdleTime(Duration.ofSeconds(20))
            .maxLifeTime(Duration.ofMinutes(5))
            .evictInBackground(Duration.ofSeconds(30))
            .build()
    private val httpClient = HttpClient.create(connectionProvider).responseTimeout(Duration.ofSeconds(10))
    private val webClient =
        webClientBuilder
            .clientConnector(ReactorClientHttpConnector(httpClient))
            .codecs { it.defaultCodecs().maxInMemorySize(2 * 1024 * 1024) }
            .build()

    suspend fun fetchMonth(
        topLeagueId: String,
        month: YearMonth,
    ): NaverSchedule {
        val response =
            webClient
                .get()
                .uri(properties.url.scheduleMonth, mapOf("month" to month.toString(), "topLeagueId" to topLeagueId))
                .retrieve()
                .bodyToMono(NaverScheduleResponse::class.java)
                .retryWhen(RETRY_SPEC)
                .awaitSingle()
        check(response.code == SUCCESS_CODE) { "Naver schedule API returned code ${response.code}" }
        return checkNotNull(response.content) { "Naver schedule API returned no content" }
    }
}
