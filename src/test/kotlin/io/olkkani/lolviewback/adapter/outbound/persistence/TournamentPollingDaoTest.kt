package io.olkkani.lolviewback.adapter.outbound.persistence

import io.olkkani.lolviewback.adapter.outbound.persistence.dao.TournamentPollingDao
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.League
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.LeagueKind
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.LogoBackdrop
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Tournament
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.time.LocalDate

@Testcontainers
@TestPropertySource(locations = ["classpath:context-test.properties"])
@SpringBootTest
@Transactional
class TournamentPollingDaoTest {
    companion object {
        @Container
        @ServiceConnection
        val postgres = PostgreSQLContainer("postgres:16-alpine")
    }

    @Autowired
    lateinit var leagueRepository: LeagueRepository

    @Autowired
    lateinit var tournamentRepository: TournamentRepository

    @Autowired
    lateinit var tournamentPollingDao: TournamentPollingDao

    @Autowired
    lateinit var entityManager: EntityManager

    private val today = LocalDate.now()

    @Test
    fun `finds a tournament in progress within the next 7 days and maps its league`() {
        val league =
            leagueRepository.save(
                League(leagueName = "LCK", logoUrl = "https://example.com/lck.png", isActive = true, logoBackdrop = LogoBackdrop.DARK),
            )
        val tournament =
            tournamentRepository.save(
                Tournament(
                    tournamentName = "LCK Summer 2026",
                    startDate = today.minusDays(30),
                    endDate = today.plusDays(3),
                    league = league,
                ),
            )
        entityManager.flush()
        entityManager.clear()

        val result = tournamentPollingDao.findInProgressTournaments()
        val found = result.single { it.id == tournament.id }

        assertEquals(tournament.id, found.id)
        assertEquals(league.id, found.league.id)
        assertEquals(LogoBackdrop.DARK, found.league.logoBackdrop)
        assertEquals(LeagueKind.REGULAR, found.league.leagueKind)
    }

    @Test
    fun `returns only tournaments of REGULAR leagues`() {
        fun inProgress(
            name: String,
            kind: LeagueKind,
        ) = tournamentRepository.save(
            Tournament(
                tournamentName = name,
                startDate = today.minusDays(1),
                endDate = today.plusDays(1),
                league =
                    leagueRepository.save(
                        League(leagueName = name, logoUrl = "https://example.com/l.png", isActive = true, leagueKind = kind),
                    ),
            ),
        )
        val regular = inProgress("Regular Cup", LeagueKind.REGULAR)
        val event = inProgress("Event Cup", LeagueKind.EVENT)
        entityManager.flush()
        entityManager.clear()

        val ids = tournamentPollingDao.findInProgressTournaments().map { it.id }

        assertTrue(regular.id in ids)
        assertTrue(event.id !in ids)
    }

    @Test
    fun `excludes tournaments that have already ended or start more than 7 days from now`() {
        val league =
            leagueRepository.save(
                League(leagueName = "LEC", logoUrl = "https://example.com/lec.png", isActive = true),
            )
        val ended =
            tournamentRepository.save(
                Tournament(
                    tournamentName = "Ended Tournament",
                    startDate = today.minusDays(60),
                    endDate = today.minusDays(1),
                    league = league,
                ),
            )
        val tooFarOut =
            tournamentRepository.save(
                Tournament(tournamentName = "Too Far Out", startDate = today.plusDays(30), endDate = today.plusDays(60), league = league),
            )
        entityManager.flush()
        entityManager.clear()

        val result = tournamentPollingDao.findInProgressTournaments()

        assertTrue(result.none { it.id == ended.id || it.id == tooFarOut.id })
    }
}
