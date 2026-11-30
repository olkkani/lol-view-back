package io.olkkani.lolviewback.adapter.outbound.client.naver

import io.olkkani.lolviewback.adapter.outbound.client.ProviderEndpointResolver
import io.olkkani.lolviewback.adapter.outbound.persistence.ProviderEndpointRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.EndpointKind
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchState
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Provider
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.ProviderEndpoint
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.web.reactive.function.client.WebClient
import reactor.core.publisher.Mono
import reactor.netty.DisposableServer
import reactor.netty.http.server.HttpServer
import java.time.YearMonth
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NaverEsportsApiClientTest {
    private var server: DisposableServer? = null
    private var requestUri: String? = null

    @AfterEach
    fun tearDown() {
        server?.disposeNow()
    }

    @Test
    fun `fetchMonth parses the real schedule response`() {
        val body = javaClass.getResource("/naver/schedule-month.json")!!.readText()

        val schedule = fetch(body)

        assertEquals(6, schedule.teams.size)
        assertEquals(22, schedule.matches.size)
        assertEquals("2026112217iI9fofC0696lol", schedule.matches.first().gameId)
        assertEquals(2, schedule.matches.first().maxMatchCount)
    }

    @Test
    fun `fetchMonth sends the schedule month endpoint request`() {
        fetch("""{"code":200,"content":{"teams":[],"matches":[]}}""")

        assertEquals("/schedule/month?month=2026-01&topLeagueId=chzzkcup&relay=false", requestUri)
    }

    @Test
    fun `fetchMonth fails when the body code is not 200`() {
        assertThrows<IllegalStateException> {
            fetch("""{"code":500,"message":"error","content":null}""")
        }
    }

    @Test
    fun `fetchMonth accepts a response larger than 256KB`() {
        val schedule = fetch("""{"code":200,"content":{"teams":[],"matches":[]},"pad":"${"a".repeat(300_000)}"}""")

        assertEquals(0, schedule.matches.size)
    }

    @Test
    fun `fetchMonth fails when code is 200 but content is null`() {
        assertThrows<IllegalStateException> {
            fetch("""{"code":200,"content":null}""")
        }
    }

    @Test
    fun `naverMatchState maps known statuses only`() {
        assertEquals(MatchState.UNSTARTED, naverMatchState("BEFORE"))
        assertEquals(MatchState.COMPLETED, naverMatchState("RESULT"))
        assertNull(naverMatchState("XYZ"))
    }

    private fun fetch(body: String) =
        runBlocking {
            server =
                HttpServer.create()
                    .host("localhost")
                    .handle { request, response ->
                        requestUri = request.uri()
                        response.header("Content-Type", "application/json").sendString(Mono.just(body))
                    }.bindNow()
            val repository = mockk<ProviderEndpointRepository>()
            every { repository.findByProviderAndKind(Provider.NAVER, EndpointKind.SCHEDULE_MONTH) } returns
                ProviderEndpoint(
                    provider = Provider.NAVER,
                    kind = EndpointKind.SCHEDULE_MONTH,
                    urlTemplate =
                        "http://localhost:${server!!.port()}/schedule/month?month={month}&topLeagueId={topLeagueId}&relay=false",
                )
            NaverEsportsApiClient(ProviderEndpointResolver(repository), WebClient.builder())
                .fetchMonth("chzzkcup", YearMonth.of(2026, 1))
        }
}
