package io.olkkani.lolviewback.adapter.outbound.client.sync

import io.olkkani.lolviewback.adapter.config.LolApiProperties
import io.olkkani.lolviewback.adapter.outbound.client.ProviderEndpointResolver
import io.olkkani.lolviewback.adapter.outbound.persistence.ProviderEndpointRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.EndpointKind
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Provider
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.ProviderEndpoint
import io.olkkani.lolviewback.application.outbound.ProviderExternalId
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.web.reactive.function.client.WebClient
import reactor.netty.DisposableServer
import reactor.netty.http.server.HttpServer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals

class LolEsportsApiClientTest {
    private var server: DisposableServer? = null

    @AfterEach
    fun tearDown() {
        server?.disposeNow()
    }

    @Test
    fun `retries when the server resets the connection before responding`() {
        val attempts = AtomicInteger(0)
        val tournamentBody =
            """
            {"data":{"leagues":[{"tournaments":[]}]}}
            """.trimIndent()

        server =
            HttpServer.create()
                .host("localhost")
                .route { routes ->
                    routes.get("/persisted/gw/getTournamentsForLeague") { _, response ->
                        if (attempts.getAndIncrement() == 0) {
                            // Abruptly reset the TCP connection instead of responding,
                            // reproducing the "Connection reset" the server can send back.
                            response
                                .withConnection { connection ->
                                    val channel = connection.channel() as io.netty.channel.socket.SocketChannel
                                    channel.config().setOption(io.netty.channel.ChannelOption.SO_LINGER, 0)
                                    channel.close()
                                }.then()
                        } else {
                            response
                                .header("Content-Type", "application/json")
                                .sendString(reactor.core.publisher.Mono.just(tournamentBody))
                        }
                    }
                }
                .bindNow()

        val client = client()

        val result =
            runBlocking {
                client.fetchTournaments(ProviderExternalId(Provider.LOLESPORTS, "98767991302996019"))
            }

        assertEquals(emptyList(), result)
        assertEquals(2, attempts.get(), "expected exactly one retry after the reset attempt")
    }

    @Test
    fun `fetchTournaments sends the tournament endpoint request`() {
        assertRequest(
            body = """{"data":{"leagues":[{"tournaments":[]}]}}""",
            expectedUri = "/persisted/gw/getTournamentsForLeague?hl=ko-KR&leagueId=98767991302996019",
        ) { fetchTournaments(league) }
    }

    @Test
    fun `fetchMatches sends the schedule endpoint request`() {
        assertRequest(
            body = """{"data":{"schedule":{"events":[]}}}""",
            expectedUri = "/persisted/gw/getSchedule?hl=ko-KR&leagueId=98767991302996019",
        ) { fetchMatches(league) }
    }

    @Test
    fun `fetchMatchesForLeague sends the schedule endpoint request`() {
        assertRequest(
            body = """{"data":{"schedule":{"events":[]}}}""",
            expectedUri = "/persisted/gw/getSchedule?hl=ko-KR&leagueId=98767991302996019",
        ) { fetchMatchesForLeague(league) }
    }

    @Test
    fun `fetchMatchSet sends the event details endpoint request`() {
        assertRequest(
            body = """{"data":{}}""",
            expectedUri = "/persisted/gw/getEventDetails?hl=ko-KR&matchId=115548128960088",
        ) { fetchMatchSet("115548128960088") }
    }

    private val league = ProviderExternalId(Provider.LOLESPORTS, "98767991302996019")

    private fun assertRequest(
        body: String,
        expectedUri: String,
        call: suspend LolEsportsApiClient.() -> Any?,
    ) {
        var uri: String? = null
        var apiKey: String? = null
        server =
            HttpServer.create()
                .host("localhost")
                .handle { request, response ->
                    uri = request.uri()
                    apiKey = request.requestHeaders().get("x-api-key")
                    response
                        .header("Content-Type", "application/json")
                        .sendString(reactor.core.publisher.Mono.just(body))
                }.bindNow()

        runBlocking { client().call() }

        assertEquals(expectedUri, uri)
        assertEquals("test-key", apiKey)
    }

    private fun client(): LolEsportsApiClient {
        val gw = "http://localhost:${server!!.port()}/persisted/gw"
        val repository = mockk<ProviderEndpointRepository>()
        mapOf(
            EndpointKind.TOURNAMENT to "$gw/getTournamentsForLeague?hl=ko-KR&leagueId={leagueId}",
            EndpointKind.MATCH to "$gw/getSchedule?hl=ko-KR&leagueId={leagueId}",
            EndpointKind.SETS to "$gw/getEventDetails?hl=ko-KR&matchId={matchId}",
        ).forEach { (kind, template) ->
            every { repository.findByProviderAndKind(Provider.LOLESPORTS, kind) } returns
                ProviderEndpoint(provider = Provider.LOLESPORTS, kind = kind, urlTemplate = template)
        }
        return LolEsportsApiClient(
            properties = LolApiProperties(key = "test-key"),
            endpointResolver = ProviderEndpointResolver(repository),
            webClientBuilder = WebClient.builder(),
        )
    }
}
