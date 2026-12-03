package io.olkkani.lolviewback.adapter.outbound.client

import io.olkkani.lolviewback.adapter.outbound.persistence.entity.EndpointKind
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Provider
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

@Testcontainers
@SpringBootTest(
    properties = [
        "spring.flyway.placeholders.lolApiUrlTournament=http://seed.test/t?leagueId=",
        "spring.flyway.placeholders.lolApiUrlMatch=http://seed.test/m?leagueId=",
        "spring.flyway.placeholders.lolApiUrlSets=http://seed.test/s?matchId=",
        "spring.flyway.placeholders.pandascoreApiUrlBrackets=http://seed.test/tournaments/",
    ],
)
class ProviderEndpointResolverTest {

    companion object {
        @Container
        @ServiceConnection
        val postgres = PostgreSQLContainer("postgres:16-alpine")
    }

    @Autowired
    lateinit var resolver: ProviderEndpointResolver

    private val seeded = mapOf(
        (Provider.LOLESPORTS to EndpointKind.TOURNAMENT) to mapOf("leagueId" to "123"),
        (Provider.LOLESPORTS to EndpointKind.MATCH) to mapOf("leagueId" to "123"),
        (Provider.LOLESPORTS to EndpointKind.SETS) to mapOf("matchId" to "456"),
        (Provider.PANDASCORE to EndpointKind.BRACKETS) to mapOf("tournamentId" to "789"),
        (Provider.NAVER to EndpointKind.SCHEDULE_MONTH) to mapOf("month" to "2026-09", "topLeagueId" to "asian_games"),
    )

    @Test
    fun `resolves every seeded endpoint without leftover placeholders`() {
        seeded.forEach { (key, params) ->
            assertFalse(resolver.resolve(key.first, key.second, params).toString().contains("{"))
        }
        assertEquals(EndpointKind.entries.toSet(), seeded.keys.map { it.second }.toSet())
    }

    @Test
    fun `legacy endpoints are the placeholder value followed by the id`() {
        val expected = mapOf(
            (Provider.LOLESPORTS to EndpointKind.TOURNAMENT) to "http://seed.test/t?leagueId=123",
            (Provider.LOLESPORTS to EndpointKind.MATCH) to "http://seed.test/m?leagueId=123",
            (Provider.LOLESPORTS to EndpointKind.SETS) to "http://seed.test/s?matchId=456",
            (Provider.PANDASCORE to EndpointKind.BRACKETS) to "http://seed.test/tournaments/789/brackets",
        )
        expected.forEach { (key, url) ->
            // boolean assert: a wiring mistake must not print a real URL
            assertTrue(resolver.resolve(key.first, key.second, seeded.getValue(key)).toString() == url, "$key")
        }
    }

    @Test
    fun `encodes parameter values once`() {
        val uri = resolver.resolve(Provider.LOLESPORTS, EndpointKind.SETS, mapOf("matchId" to "a&b c"))

        assertTrue(uri.toString() == "http://seed.test/s?matchId=a%26b%20c")
    }

    @Test
    fun `fails when no row exists`() {
        val e = assertThrows(IllegalStateException::class.java) {
            resolver.resolve(Provider.NAVER, EndpointKind.MATCH, emptyMap())
        }

        assertTrue(e.message!!.contains("NAVER") && e.message!!.contains("MATCH"))
    }

    @Test
    fun `fails when a placeholder is left unfilled`() {
        assertThrows(IllegalStateException::class.java) {
            resolver.resolve(Provider.NAVER, EndpointKind.SCHEDULE_MONTH, mapOf("month" to "2026-09"))
        }
    }
}
