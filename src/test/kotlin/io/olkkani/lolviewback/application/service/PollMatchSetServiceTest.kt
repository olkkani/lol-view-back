package io.olkkani.lolviewback.application.service

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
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
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Club
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchSet
import io.olkkani.lolviewback.adapter.outbound.persistence.projection.MatchParticipantClubProjection
import io.mockk.slot
import org.junit.jupiter.api.Assertions.assertEquals
import io.olkkani.lolviewback.adapter.outbound.persistence.MatchRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.MatchSetDao
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.MatchSetRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.League
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.LeagueKind
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Match
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchState
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchType
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Tournament
import io.olkkani.lolviewback.application.outbound.LolApiClientPort
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZonedDateTime

class PollMatchSetServiceTest {

    private fun match(apiId: String = "match-1") = Match(
        startTime = ZonedDateTime.now(),
        matchType = MatchType.BO3,
        matchState = MatchState.IN_PROGRESS,
        matchLabel = "Week 1",
        matchApiId = apiId,
        tournament = Tournament(
            tournamentName = "LCK 2026 Spring",
            startDate = LocalDate.now().minusDays(3),
            endDate = LocalDate.now().plusDays(30),
            league = League(
                leagueName = "LCK",
                logoUrl = "https://example.com/lck.png",
                isActive = true,
            ),
        ),
    )

    @Test
    fun `skips syncing a match when the api reports no event data yet`() = runBlocking {
        val apiClientPort = mockk<LolApiClientPort>()
        val matchRepository = mockk<MatchRepository>()
        val matchSetRepository = mockk<MatchSetRepository>()
        val clubRepository = mockk<ClubRepository>()
        val matchSetDao = mockk<MatchSetDao>()

        val inProgressMatch = match()

        every { matchRepository.findAllByMatchStateAndTournamentLeagueLeagueKind(MatchState.IN_PROGRESS, LeagueKind.REGULAR) } returns listOf(inProgressMatch)
        every { matchSetDao.findWinCountsByMatchIdIn(any(), any()) } returns emptyList()
        every { matchSetDao.findParticipantClubsByMatchIdIn(any()) } returns emptyList()
        coEvery { apiClientPort.fetchMatchSet(inProgressMatch.matchApiId) } returns null

        val service = PollMatchSetService(apiClientPort, matchRepository, matchSetRepository, clubRepository, matchSetDao)

        service.syncMatchSets()

        verify(exactly = 0) { matchSetRepository.save(any()) }
        verify(exactly = 0) { matchRepository.save(any()) }
    }

    @Test
    fun `saves the first completed set of a fresh match even though no match_sets rows exist yet`() = runBlocking {
        val apiClientPort = mockk<LolApiClientPort>()
        val matchRepository = mockk<MatchRepository>()
        val matchSetRepository = mockk<MatchSetRepository>()
        val clubRepository = mockk<ClubRepository>()
        val matchSetDao = mockk<MatchSetDao>()

        val inProgressMatch = match()
        val t1 = Club(isActive = true)
        val gen = Club(isActive = true)

        every { matchRepository.findAllByMatchStateAndTournamentLeagueLeagueKind(MatchState.IN_PROGRESS, LeagueKind.REGULAR) } returns listOf(inProgressMatch)
        every { matchRepository.getReferenceById(inProgressMatch.id) } returns inProgressMatch
        every { matchSetDao.findWinCountsByMatchIdIn(any(), any()) } returns emptyList()
        every { matchSetDao.findParticipantClubsByMatchIdIn(any()) } returns listOf(
            MatchParticipantClubProjection(inProgressMatch.id, t1.id, "T1"),
            MatchParticipantClubProjection(inProgressMatch.id, gen.id, "GEN"),
        )
        every { clubRepository.getReferenceById(t1.id) } returns t1
        val saved = slot<MatchSet>()
        every { matchSetRepository.save(capture(saved)) } answers { saved.captured }

        fun team(code: String, wins: Int) = TeamResponse("id-$code", code, code, "img", ResultResponse(wins))
        coEvery { apiClientPort.fetchMatchSet(inProgressMatch.matchApiId) } returns MatchSetApiResponse(
            id = "e1",
            type = "match",
            tournament = TournamentResponse("t"),
            league = LeagueResponse("l", "lck", "img", "LCK"),
            match = MatchResponse(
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
}
