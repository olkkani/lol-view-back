package io.olkkani.lolviewback.application.service

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.GameResponse
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.LeagueResponse
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.MatchResponse
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.MatchSetApiResponse
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.ResultResponse
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.SetState
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.StrategyResponse
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.TeamResponse
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.TournamentResponse
import io.olkkani.lolviewback.adapter.outbound.persistence.ClubRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.MatchRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.MatchSetDao
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.MatchSetRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Club
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.League
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.LeagueKind
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Match
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchSet
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchState
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchType
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Tournament
import io.olkkani.lolviewback.adapter.outbound.persistence.projection.MatchParticipantClubProjection
import io.olkkani.lolviewback.application.outbound.LolApiClientPort
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZonedDateTime

class PollMatchSetServiceTest {
    private fun match(
        apiId: String = "match-1",
        type: MatchType = MatchType.BO3,
    ) = Match(
        startTime = ZonedDateTime.now(),
        matchType = type,
        matchState = MatchState.IN_PROGRESS,
        matchLabel = "Week 1",
        matchApiId = apiId,
        tournament =
            Tournament(
                tournamentName = "LCK 2026 Spring",
                startDate = LocalDate.now().minusDays(3),
                endDate = LocalDate.now().plusDays(30),
                league =
                    League(
                        leagueName = "LCK",
                        logoUrl = "https://example.com/lck.png",
                        isActive = true,
                    ),
            ),
    )

    @Test
    fun `skips syncing a match when the api reports no event data yet`() =
        runBlocking {
            val apiClientPort = mockk<LolApiClientPort>()
            val matchRepository = mockk<MatchRepository>()
            val matchSetRepository = mockk<MatchSetRepository>()
            val clubRepository = mockk<ClubRepository>()
            val matchSetDao = mockk<MatchSetDao>()

            val inProgressMatch = match()

            every { matchRepository.findAllByMatchStateAndTournamentLeagueLeagueKind(MatchState.IN_PROGRESS, LeagueKind.REGULAR) } returns
                listOf(inProgressMatch)
            every { matchSetDao.findWinCountsByMatchIdIn(any(), any()) } returns emptyList()
            every { matchSetDao.findParticipantClubsByMatchIdIn(any()) } returns emptyList()
            coEvery { apiClientPort.fetchMatchSet(inProgressMatch.matchApiId) } returns null

            val service = PollMatchSetService(apiClientPort, matchRepository, matchSetRepository, clubRepository, matchSetDao)

            service.syncMatchSets()

            verify(exactly = 0) { matchSetRepository.save(any()) }
            verify(exactly = 0) { matchRepository.save(any()) }
        }

    @Test
    fun `saves the first completed set of a fresh match even though no match_sets rows exist yet`() =
        runBlocking {
            val apiClientPort = mockk<LolApiClientPort>()
            val matchRepository = mockk<MatchRepository>()
            val matchSetRepository = mockk<MatchSetRepository>()
            val clubRepository = mockk<ClubRepository>()
            val matchSetDao = mockk<MatchSetDao>()

            val inProgressMatch = match()
            val t1 = Club(isActive = true)
            val gen = Club(isActive = true)

            every { matchRepository.findAllByMatchStateAndTournamentLeagueLeagueKind(MatchState.IN_PROGRESS, LeagueKind.REGULAR) } returns
                listOf(inProgressMatch)
            every { matchRepository.getReferenceById(inProgressMatch.id) } returns inProgressMatch
            every { matchSetDao.findWinCountsByMatchIdIn(any(), any()) } returns emptyList()
            every { matchSetDao.findParticipantClubsByMatchIdIn(any()) } returns
                listOf(
                    MatchParticipantClubProjection(inProgressMatch.id, t1.id, "T1"),
                    MatchParticipantClubProjection(inProgressMatch.id, gen.id, "GEN"),
                )
            every { clubRepository.getReferenceById(t1.id) } returns t1
            val saved = slot<MatchSet>()
            every { matchSetRepository.save(capture(saved)) } answers { saved.captured }

            fun team(
                code: String,
                wins: Int,
            ) = TeamResponse("id-$code", code, code, "img", ResultResponse(wins))
            coEvery { apiClientPort.fetchMatchSet(inProgressMatch.matchApiId) } returns
                MatchSetApiResponse(
                    id = "e1",
                    type = "match",
                    tournament = TournamentResponse("t"),
                    league = LeagueResponse("l", "lck", "img", "LCK"),
                    match =
                        MatchResponse(
                            strategy = StrategyResponse(3),
                            teams = listOf(team("T1", 1), team("GEN", 0)),
                            games = listOf(GameResponse(1, "g1", SetState.COMPLETED, emptyList(), emptyList())),
                        ),
                    streams = emptyList(),
                )

            PollMatchSetService(apiClientPort, matchRepository, matchSetRepository, clubRepository, matchSetDao)
                .syncMatchSets()

            assertEquals("g1", saved.captured.setApiId)
            assertEquals(t1.id, saved.captured.club.id)
        }

    @Test
    fun `fromBestOfCount maps supported counts and rejects others`() {
        assertEquals(
            listOf("BO1", "BO2", "BO3", "BO5"),
            listOf(1, 2, 3, 5).map { MatchType.fromBestOfCount(it).name },
        )
        assertThrows(IllegalArgumentException::class.java) { MatchType.fromBestOfCount(7) }
    }

    @Test
    fun `completes a match only once a team reaches the clinching win count for its type`() {
        listOf(MatchType.BO1 to 1, MatchType.fromBestOfCount(2) to 2, MatchType.BO3 to 2, MatchType.BO5 to 3)
            .forEach { (type, clinch) ->
                assertEquals(MatchState.IN_PROGRESS, stateAfterSync(type, clinch - 1, 0), "$type below clinch")
                assertEquals(MatchState.COMPLETED, stateAfterSync(type, clinch, 0), "$type at clinch")
            }
    }

    @Test
    fun `does not complete a BO2 match at one win each`() {
        assertEquals(MatchState.IN_PROGRESS, stateAfterSync(MatchType.fromBestOfCount(2), 1, 1))
    }

    private fun stateAfterSync(
        type: MatchType,
        winsA: Int,
        winsB: Int,
    ): MatchState =
        runBlocking {
            val apiClientPort = mockk<LolApiClientPort>()
            val matchRepository = mockk<MatchRepository>()
            val matchSetRepository = mockk<MatchSetRepository>()
            val clubRepository = mockk<ClubRepository>()
            val matchSetDao = mockk<MatchSetDao>()

            val inProgressMatch = match(type = type)
            val t1 = Club(isActive = true)
            val gen = Club(isActive = true)

            every { matchRepository.findAllByMatchStateAndTournamentLeagueLeagueKind(MatchState.IN_PROGRESS, LeagueKind.REGULAR) } returns
                listOf(inProgressMatch)
            every { matchRepository.getReferenceById(inProgressMatch.id) } returns inProgressMatch
            every { matchRepository.save(any()) } returns inProgressMatch
            every { matchSetDao.findWinCountsByMatchIdIn(any(), any()) } returns emptyList()
            every { matchSetDao.findParticipantClubsByMatchIdIn(any()) } returns
                listOf(
                    MatchParticipantClubProjection(inProgressMatch.id, t1.id, "T1"),
                    MatchParticipantClubProjection(inProgressMatch.id, gen.id, "GEN"),
                )
            every { clubRepository.getReferenceById(t1.id) } returns t1
            every { clubRepository.getReferenceById(gen.id) } returns gen
            every { matchSetRepository.save(any()) } answers { firstArg() }

            fun team(
                code: String,
                wins: Int,
            ) = TeamResponse("id-$code", code, code, "img", ResultResponse(wins))
            val games = (1..winsA + winsB).map { GameResponse(it, "g$it", SetState.COMPLETED, emptyList(), emptyList()) }
            coEvery { apiClientPort.fetchMatchSet(inProgressMatch.matchApiId) } returns
                MatchSetApiResponse(
                    id = "e1",
                    type = "match",
                    tournament = TournamentResponse("t"),
                    league = LeagueResponse("l", "lck", "img", "LCK"),
                    match =
                        MatchResponse(
                            strategy = StrategyResponse(5),
                            teams = listOf(team("T1", winsA), team("GEN", winsB)),
                            games = games,
                        ),
                    streams = emptyList(),
                )

            PollMatchSetService(apiClientPort, matchRepository, matchSetRepository, clubRepository, matchSetDao)
                .syncMatchSets()

            inProgressMatch.matchState
        }
}
