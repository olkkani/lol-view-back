package io.olkkani.lolviewback.application.service

import io.olkkani.lolviewback.adapter.inbound.web.dto.ExternalIdRequest
import io.olkkani.lolviewback.adapter.inbound.web.dto.LeagueRequest
import io.olkkani.lolviewback.adapter.outbound.persistence.LeagueExternalIdRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.LeagueRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.LeagueKind
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Provider
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

/**
 * Exercises LeagueService.create against a real Postgres instance, because the
 * transactional-rollback behavior (a duplicate external_id must undo the already-saved
 * League row, not leave it orphaned) can't be verified with mocked repositories.
 *
 * NOT_SUPPORTED: @DataJpaTest normally wraps each test in its own rolled-back transaction.
 * Here that would make create()'s @Transactional join the test's ambient transaction, so a
 * constraint violation would abort it and poison every later statement (Postgres refuses
 * further commands once a transaction is aborted) - including the row-count assertion this
 * test needs to run afterwards. Suspending it lets create() run its own real, independent
 * transaction, matching how it behaves in production.
 */
@Testcontainers
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import(LeagueServiceIntegrationTest.ServiceUnderTestConfig::class)
class LeagueServiceIntegrationTest {
    companion object {
        @Container
        @ServiceConnection
        val postgres = PostgreSQLContainer("postgres:16-alpine")
    }

    @TestConfiguration
    class ServiceUnderTestConfig {
        @Bean
        fun leagueService(
            leagueRepository: LeagueRepository,
            leagueExternalIdRepository: LeagueExternalIdRepository,
        ) = LeagueService(leagueRepository, leagueExternalIdRepository)
    }

    @Autowired
    lateinit var leagueService: LeagueService

    @Autowired
    lateinit var leagueRepository: LeagueRepository

    private fun request(externalId: String) =
        LeagueRequest(
            leagueName = "LCK Challengers",
            logoUrl = "url",
            logoBackdrop = null,
            externalIds = listOf(ExternalIdRequest(provider = Provider.LOLESPORTS, externalId = externalId)),
        )

    @Test
    fun `create persists the league and its external ids together`() {
        val result = leagueService.create(request("unique-${System.nanoTime()}"))

        val persisted = leagueRepository.findById(result.id)
        assertEquals(true, persisted.isPresent)
        assertEquals(1, result.externalIds.size)
    }

    @Test
    fun `create rolls back the whole league when two external ids collide on the same provider`() {
        // The unique constraint is on (entity_id, provider): both external ids below get the new
        // league's entity id, so the second save violates the constraint and must roll back the
        // already-saved League row along with the first external id.
        val leagueName = "LCK Challengers Rollback ${System.nanoTime()}"

        assertThrows<DataIntegrityViolationException> {
            leagueService.create(
                request("first").copy(
                    leagueName = leagueName,
                    externalIds =
                        listOf(
                            ExternalIdRequest(provider = Provider.LOLESPORTS, externalId = "first"),
                            ExternalIdRequest(provider = Provider.LOLESPORTS, externalId = "second"),
                        ),
                ),
            )
        }

        assertEquals(emptyList<Long>(), leagueRepository.findAll().filter { it.leagueName == leagueName }.map { it.id })
    }

    @Test
    fun `getById reflects a league's persisted external ids`() {
        val created = leagueService.create(request("unique-${System.nanoTime()}"))

        val fetched = leagueService.getById(created.id)

        assertEquals(1, fetched.externalIds.size)
        assertFalse(fetched.externalIds[0].externalId.isBlank())
    }

    @Test
    fun `create without leagueKind defaults to REGULAR`() {
        val result = leagueService.create(request("unique-${System.nanoTime()}"))

        assertEquals(LeagueKind.REGULAR, leagueService.getById(result.id).leagueKind)
    }

    @Test
    fun `create with EVENT persists EVENT`() {
        val result = leagueService.create(request("unique-${System.nanoTime()}").copy(leagueKind = LeagueKind.EVENT))

        assertEquals(LeagueKind.EVENT, leagueService.getById(result.id).leagueKind)
    }

    @Test
    fun `update without leagueKind keeps EVENT`() {
        val created = leagueService.create(request("unique-${System.nanoTime()}").copy(leagueKind = LeagueKind.EVENT))

        leagueService.update(created.id, request("unused"))

        assertEquals(LeagueKind.EVENT, leagueService.getById(created.id).leagueKind)
    }

    @Test
    fun `update with EVENT changes a REGULAR league to EVENT`() {
        val created = leagueService.create(request("unique-${System.nanoTime()}"))

        leagueService.update(created.id, request("unused").copy(leagueKind = LeagueKind.EVENT))

        assertEquals(LeagueKind.EVENT, leagueService.getById(created.id).leagueKind)
    }
}
