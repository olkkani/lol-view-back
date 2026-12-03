package io.olkkani.lolviewback.application.service

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.MatchScheduleEvent
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.MatchScheduleEventMatch
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.MatchScheduleEventStrategy
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.MatchScheduleEventTeam
import io.olkkani.lolviewback.adapter.outbound.persistence.TournamentRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.ClubProfileRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.MatchPollTarget
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.MatchPollingDao
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.TournamentPollingDao
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Club
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.ClubProfile
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.League
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Match
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchParticipant
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchState
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchType
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Provider
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Tournament
import io.olkkani.lolviewback.application.outbound.LolApiClientPort
import io.olkkani.lolviewback.application.outbound.ProviderExternalId
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZonedDateTime

class PollMatchDataServiceTest {
    private val tournamentRepository = mockk<TournamentRepository>()
    private val tournamentPollingDao = mockk<TournamentPollingDao>()
    private val matchPollingDao = mockk<MatchPollingDao>()
    private val clubProfileRepository = mockk<ClubProfileRepository>()
    private val apiClientPort = mockk<LolApiClientPort>()
    private val externalIdLookupService = mockk<ExternalIdLookupService>()

    private val service =
        PollMatchDataService(
            tournamentRepository,
            tournamentPollingDao,
            matchPollingDao,
            clubProfileRepository,
            apiClientPort,
            externalIdLookupService,
        )

    private fun league() =
        League(
            leagueName = "LCK",
            logoUrl = "https://example.com/lck.png",
            isActive = true,
        )

    private fun tournament(league: League) =
        Tournament(
            id = 1L,
            tournamentName = "LCK 2026 Spring",
            startDate = LocalDate.now().minusDays(3),
            endDate = LocalDate.now().plusDays(30),
            league = league,
        )

    private fun team(
        code: String,
        name: String = code,
    ) = MatchScheduleEventTeam(
        name = name,
        code = code,
        image = "https://example.com/$code.png",
    )

    private fun scheduleEvent(
        matchApiId: String,
        state: String = "unstarted",
        teams: List<MatchScheduleEventTeam> = listOf(team("T1"), team("GEN")),
        boCount: Int = 3,
    ) = MatchScheduleEvent(
        startTime = ZonedDateTime.now(),
        state = state,
        blockName = "Week 1",
        match =
            MatchScheduleEventMatch(
                id = matchApiId,
                teams = teams,
                strategy = MatchScheduleEventStrategy(type = "bestOf", count = boCount),
            ),
    )

    private fun clubProfile(
        abbreviation: String,
        club: Club? = Club(isActive = true),
    ) = ClubProfile(
        clubName = abbreviation,
        abbreviation = abbreviation,
        logoUrl = "https://example.com/$abbreviation.png",
        effectiveFrom = LocalDate.now().minusYears(1),
        club = club,
    )

    /** [MatchPollingDao.upsertMatches] returns each argument with a stand-in id and its matchApiId, like the DB round-trip. */
    private fun stubUpsertMatches() {
        every { matchPollingDao.upsertMatches(any<List<Match>>()) } answers {
            firstArg<List<Match>>().mapIndexed { index, match -> match.also { it.id = index + 1L } }
        }
    }

    @Test
    fun `saves an unstarted match for an in-progress tournament`() =
        runBlocking {
            val league = league()
            val tournament = tournament(league)
            val event = scheduleEvent("match-new")

            every { tournamentPollingDao.findInProgressTournaments() } returns listOf(tournament)
            every { tournamentRepository.getReferenceById(tournament.id) } returns tournament
            every { externalIdLookupService.resolveLeague(league, Provider.LOLESPORTS) } returns "lck-api-id"
            coEvery { apiClientPort.fetchMatches(ProviderExternalId(Provider.LOLESPORTS, "lck-api-id")) } returns listOf(event)
            stubUpsertMatches()
            every { clubProfileRepository.findByAbbreviationIn(any()) } returns listOf(clubProfile("T1"), clubProfile("GEN"))
            every { clubProfileRepository.findByAbbreviation("TBD") } returns null
            every { matchPollingDao.upsertParticipants(any<List<MatchParticipant>>()) } returns Unit

            service.syncUpcomingMatches()

            verify(exactly = 1) {
                matchPollingDao.upsertMatches(
                    match<List<Match>> { matches ->
                        matches.size == 1 &&
                            matches[0].matchApiId == "match-new" &&
                            matches[0].matchType == MatchType.BO3 &&
                            matches[0].matchLabel == "Week 1"
                    },
                )
            }
        }

    @Test
    fun `does not save events that are not unstarted`() =
        runBlocking {
            val league = league()
            val tournament = tournament(league)
            val completedEvent = scheduleEvent("match-completed", state = "completed")
            val inProgressEvent = scheduleEvent("match-in-progress", state = "inProgress")

            every { tournamentPollingDao.findInProgressTournaments() } returns listOf(tournament)
            every { externalIdLookupService.resolveLeague(league, Provider.LOLESPORTS) } returns "lck-api-id"
            coEvery { apiClientPort.fetchMatches(ProviderExternalId(Provider.LOLESPORTS, "lck-api-id")) } returns
                listOf(completedEvent, inProgressEvent)

            service.syncUpcomingMatches()

            verify(exactly = 0) { matchPollingDao.upsertMatches(any<List<Match>>()) }
            verify(exactly = 0) { tournamentRepository.getReferenceById(any()) }
        }

    @Test
    fun `does not call the api client when no tournament is in progress`() =
        runBlocking {
            every { tournamentPollingDao.findInProgressTournaments() } returns emptyList()

            service.syncUpcomingMatches()

            coVerify(exactly = 0) { apiClientPort.fetchMatches(any()) }
            verify(exactly = 0) { matchPollingDao.upsertMatches(any<List<Match>>()) }
        }

    @Test
    fun `reuses existing club profiles instead of creating new ones`() =
        runBlocking {
            val league = league()
            val tournament = tournament(league)
            val event = scheduleEvent("match-new", teams = listOf(team("T1"), team("GEN")))

            every { tournamentPollingDao.findInProgressTournaments() } returns listOf(tournament)
            every { tournamentRepository.getReferenceById(tournament.id) } returns tournament
            every { externalIdLookupService.resolveLeague(league, Provider.LOLESPORTS) } returns "lck-api-id"
            coEvery { apiClientPort.fetchMatches(ProviderExternalId(Provider.LOLESPORTS, "lck-api-id")) } returns listOf(event)
            stubUpsertMatches()
            every { clubProfileRepository.findByAbbreviationIn(setOf("T1", "GEN")) } returns
                listOf(clubProfile("T1"), clubProfile("GEN"))
            every { clubProfileRepository.findByAbbreviation("TBD") } returns null
            every { matchPollingDao.upsertParticipants(any<List<MatchParticipant>>()) } returns Unit

            service.syncUpcomingMatches()

            verify(exactly = 0) { clubProfileRepository.saveAll(any<List<ClubProfile>>()) }
        }

    @Test
    fun `creates new club profiles only for unregistered teams, in a single batch`() =
        runBlocking {
            val league = league()
            val tournament = tournament(league)
            val event = scheduleEvent("match-new", teams = listOf(team("T1"), team("NEW", name = "New Team")))

            every { tournamentPollingDao.findInProgressTournaments() } returns listOf(tournament)
            every { tournamentRepository.getReferenceById(tournament.id) } returns tournament
            every { externalIdLookupService.resolveLeague(league, Provider.LOLESPORTS) } returns "lck-api-id"
            coEvery { apiClientPort.fetchMatches(ProviderExternalId(Provider.LOLESPORTS, "lck-api-id")) } returns listOf(event)
            stubUpsertMatches()
            every { clubProfileRepository.findByAbbreviationIn(setOf("T1", "NEW")) } returns listOf(clubProfile("T1"))
            every { clubProfileRepository.saveAll(any<List<ClubProfile>>()) } answers { firstArg() }
            every { clubProfileRepository.findByAbbreviation("TBD") } returns null
            every { matchPollingDao.upsertParticipants(any<List<MatchParticipant>>()) } returns Unit

            service.syncUpcomingMatches()

            verify(exactly = 1) {
                clubProfileRepository.saveAll(
                    match<List<ClubProfile>> { profiles ->
                        profiles.size == 1 && profiles[0].abbreviation == "NEW" && profiles[0].clubName == "New Team"
                    },
                )
            }
        }

    @Test
    fun `saves a match participant for every team on the match, in one batch`() =
        runBlocking {
            val league = league()
            val tournament = tournament(league)
            val event = scheduleEvent("match-new", teams = listOf(team("T1"), team("GEN")))

            every { tournamentPollingDao.findInProgressTournaments() } returns listOf(tournament)
            every { tournamentRepository.getReferenceById(tournament.id) } returns tournament
            every { externalIdLookupService.resolveLeague(league, Provider.LOLESPORTS) } returns "lck-api-id"
            coEvery { apiClientPort.fetchMatches(ProviderExternalId(Provider.LOLESPORTS, "lck-api-id")) } returns listOf(event)
            stubUpsertMatches()
            every { clubProfileRepository.findByAbbreviationIn(setOf("T1", "GEN")) } returns
                listOf(clubProfile("T1"), clubProfile("GEN"))
            every { clubProfileRepository.findByAbbreviation("TBD") } returns null
            val savedParticipants = slot<List<MatchParticipant>>()
            every { matchPollingDao.upsertParticipants(capture(savedParticipants)) } returns Unit

            service.syncUpcomingMatches()

            assertEquals(2, savedParticipants.captured.size)
            assertEquals(setOf("T1", "GEN"), savedParticipants.captured.map { it.clubProfile.abbreviation }.toSet())
            assertTrue(savedParticipants.captured.all { it.match.matchApiId == "match-new" })
        }

    @Test
    fun `does not throw when an existing club profile has no linked club`() =
        runBlocking {
            val league = league()
            val tournament = tournament(league)
            val event = scheduleEvent("match-new", teams = listOf(team("T1")))

            every { tournamentPollingDao.findInProgressTournaments() } returns listOf(tournament)
            every { tournamentRepository.getReferenceById(tournament.id) } returns tournament
            every { externalIdLookupService.resolveLeague(league, Provider.LOLESPORTS) } returns "lck-api-id"
            coEvery { apiClientPort.fetchMatches(ProviderExternalId(Provider.LOLESPORTS, "lck-api-id")) } returns listOf(event)
            stubUpsertMatches()
            every { clubProfileRepository.findByAbbreviationIn(setOf("T1")) } returns listOf(clubProfile("T1", club = null))
            every { clubProfileRepository.findByAbbreviation("TBD") } returns null
            val savedParticipants = slot<List<MatchParticipant>>()
            every { matchPollingDao.upsertParticipants(capture(savedParticipants)) } returns Unit

            service.syncUpcomingMatches()

            assertNull(savedParticipants.captured.single().club)
        }

    @Test
    fun `resolves a TBD team to the pre-seeded canonical profile without creating a new one`() =
        runBlocking {
            val league = league()
            val tournament = tournament(league)
            val event = scheduleEvent("match-tbd", teams = listOf(team("T1"), team("TBD")))
            val tbdProfile = clubProfile("TBD", club = null)

            every { tournamentPollingDao.findInProgressTournaments() } returns listOf(tournament)
            every { tournamentRepository.getReferenceById(tournament.id) } returns tournament
            every { externalIdLookupService.resolveLeague(league, Provider.LOLESPORTS) } returns "lck-api-id"
            coEvery { apiClientPort.fetchMatches(ProviderExternalId(Provider.LOLESPORTS, "lck-api-id")) } returns listOf(event)
            stubUpsertMatches()
            every { clubProfileRepository.findByAbbreviationIn(setOf("T1")) } returns listOf(clubProfile("T1"))
            every { clubProfileRepository.findByAbbreviation("TBD") } returns tbdProfile
            val savedParticipants = slot<List<MatchParticipant>>()
            every { matchPollingDao.upsertParticipants(capture(savedParticipants)) } returns Unit
            every { matchPollingDao.deleteStaleTbdParticipants(any(), any()) } returns Unit

            service.syncUpcomingMatches()

            verify(exactly = 0) { clubProfileRepository.saveAll(any<List<ClubProfile>>()) }
            assertEquals(2, savedParticipants.captured.size)
            assertTrue(savedParticipants.captured.any { it.clubProfile.abbreviation == "TBD" && it.clubProfile.id == tbdProfile.id })
        }

    @Test
    fun `both slots TBD on the same match resolve to a single shared participant row`() =
        runBlocking {
            val league = league()
            val tournament = tournament(league)
            val event = scheduleEvent("match-both-tbd", teams = listOf(team("TBD"), team("TBD")))
            val tbdProfile = clubProfile("TBD", club = null)

            every { tournamentPollingDao.findInProgressTournaments() } returns listOf(tournament)
            every { tournamentRepository.getReferenceById(tournament.id) } returns tournament
            every { externalIdLookupService.resolveLeague(league, Provider.LOLESPORTS) } returns "lck-api-id"
            coEvery { apiClientPort.fetchMatches(ProviderExternalId(Provider.LOLESPORTS, "lck-api-id")) } returns listOf(event)
            stubUpsertMatches()
            every { clubProfileRepository.findByAbbreviationIn(emptySet()) } returns emptyList()
            every { clubProfileRepository.findByAbbreviation("TBD") } returns tbdProfile
            val savedParticipants = slot<List<MatchParticipant>>()
            every { matchPollingDao.upsertParticipants(capture(savedParticipants)) } returns Unit
            every { matchPollingDao.deleteStaleTbdParticipants(any(), any()) } returns Unit

            service.syncUpcomingMatches()

            assertEquals(2, savedParticipants.captured.size)
            assertTrue(savedParticipants.captured.all { it.clubProfile.abbreviation == "TBD" })
        }

    @Test
    fun `re-polling the same match does not duplicate the upsertMatches input across two runs`() =
        runBlocking {
            val league = league()
            val tournament = tournament(league)
            val event = scheduleEvent("match-repeat")

            every { tournamentPollingDao.findInProgressTournaments() } returns listOf(tournament)
            every { tournamentRepository.getReferenceById(tournament.id) } returns tournament
            every { externalIdLookupService.resolveLeague(league, Provider.LOLESPORTS) } returns "lck-api-id"
            coEvery { apiClientPort.fetchMatches(ProviderExternalId(Provider.LOLESPORTS, "lck-api-id")) } returns listOf(event)
            stubUpsertMatches()
            every { clubProfileRepository.findByAbbreviationIn(any()) } returns listOf(clubProfile("T1"), clubProfile("GEN"))
            every { clubProfileRepository.findByAbbreviation("TBD") } returns null
            every { matchPollingDao.upsertParticipants(any<List<MatchParticipant>>()) } returns Unit

            service.syncUpcomingMatches()
            service.syncUpcomingMatches()

            verify(exactly = 2) { matchPollingDao.upsertMatches(any<List<Match>>()) }
        }

    @Test
    fun `calls deleteStaleTbdParticipants after upsertParticipants with the batch's match ids and the TBD profile id`() =
        runBlocking {
            val league = league()
            val tournament = tournament(league)
            val eventA = scheduleEvent("match-a", teams = listOf(team("T1"), team("GEN")))
            val eventB = scheduleEvent("match-b", teams = listOf(team("T1"), team("TBD")))
            val tbdProfile = clubProfile("TBD", club = null)

            every { tournamentPollingDao.findInProgressTournaments() } returns listOf(tournament)
            every { tournamentRepository.getReferenceById(tournament.id) } returns tournament
            every { externalIdLookupService.resolveLeague(league, Provider.LOLESPORTS) } returns "lck-api-id"
            coEvery { apiClientPort.fetchMatches(ProviderExternalId(Provider.LOLESPORTS, "lck-api-id")) } returns listOf(eventA, eventB)
            stubUpsertMatches()
            every { clubProfileRepository.findByAbbreviationIn(setOf("T1", "GEN")) } returns
                listOf(clubProfile("T1"), clubProfile("GEN"))
            every { clubProfileRepository.findByAbbreviation("TBD") } returns tbdProfile
            every { matchPollingDao.upsertParticipants(any<List<MatchParticipant>>()) } returns Unit
            every { matchPollingDao.deleteStaleTbdParticipants(any(), any()) } returns Unit

            service.syncUpcomingMatches()

            verify(exactly = 1) {
                matchPollingDao.deleteStaleTbdParticipants(
                    match<List<Long>> { it.toSet() == setOf(1L, 2L) },
                    tbdProfile.id,
                )
            }
            verifyOrder {
                matchPollingDao.upsertParticipants(any<List<MatchParticipant>>())
                matchPollingDao.deleteStaleTbdParticipants(any(), any())
            }
        }

    @Test
    fun `still calls deleteStaleTbdParticipants when no match in the batch has a TBD team`() =
        runBlocking {
            // A match's LAST TBD slot can resolve in a poll whose batch has no TBD-coded team
            // anywhere (e.g. this poll is [T1, GEN], both already real) — cleanup for that
            // match's now-stale TBD row must not depend on the current batch containing TBD.
            val league = league()
            val tournament = tournament(league)
            val event = scheduleEvent("match-clean", teams = listOf(team("T1"), team("GEN")))
            val tbdProfile = clubProfile("TBD", club = null)

            every { tournamentPollingDao.findInProgressTournaments() } returns listOf(tournament)
            every { tournamentRepository.getReferenceById(tournament.id) } returns tournament
            every { externalIdLookupService.resolveLeague(league, Provider.LOLESPORTS) } returns "lck-api-id"
            coEvery { apiClientPort.fetchMatches(ProviderExternalId(Provider.LOLESPORTS, "lck-api-id")) } returns listOf(event)
            stubUpsertMatches()
            every { clubProfileRepository.findByAbbreviationIn(setOf("T1", "GEN")) } returns
                listOf(clubProfile("T1"), clubProfile("GEN"))
            every { clubProfileRepository.findByAbbreviation("TBD") } returns tbdProfile
            every { matchPollingDao.upsertParticipants(any<List<MatchParticipant>>()) } returns Unit
            every { matchPollingDao.deleteStaleTbdParticipants(any(), any()) } returns Unit

            service.syncUpcomingMatches()

            verify(exactly = 1) {
                matchPollingDao.deleteStaleTbdParticipants(
                    match<List<Long>> { it == listOf(1L) },
                    tbdProfile.id,
                )
            }
        }

    @Test
    fun `skips deleteStaleTbdParticipants cleanup without throwing when the canonical TBD profile is missing`() =
        runBlocking {
            val league = league()
            val tournament = tournament(league)
            val event = scheduleEvent("match-clean", teams = listOf(team("T1"), team("GEN")))

            every { tournamentPollingDao.findInProgressTournaments() } returns listOf(tournament)
            every { tournamentRepository.getReferenceById(tournament.id) } returns tournament
            every { externalIdLookupService.resolveLeague(league, Provider.LOLESPORTS) } returns "lck-api-id"
            coEvery { apiClientPort.fetchMatches(ProviderExternalId(Provider.LOLESPORTS, "lck-api-id")) } returns listOf(event)
            stubUpsertMatches()
            every { clubProfileRepository.findByAbbreviationIn(setOf("T1", "GEN")) } returns
                listOf(clubProfile("T1"), clubProfile("GEN"))
            every { clubProfileRepository.findByAbbreviation("TBD") } returns null
            every { matchPollingDao.upsertParticipants(any<List<MatchParticipant>>()) } returns Unit

            service.syncUpcomingMatches()

            verify(exactly = 0) { matchPollingDao.deleteStaleTbdParticipants(any(), any()) }
        }

    @Test
    fun `syncMatchStates updates only matches whose api state differs from the saved state`() =
        runBlocking {
            val league = league()
            val targets =
                listOf(
                    MatchPollTarget("m-started", MatchState.UNSTARTED, league),
                    MatchPollTarget("m-finished", MatchState.IN_PROGRESS, league),
                    MatchPollTarget("m-same", MatchState.IN_PROGRESS, league),
                )

            every { matchPollingDao.findMatchesToPoll(any()) } returns targets
            every { externalIdLookupService.resolveLeague(league, Provider.LOLESPORTS) } returns "lck-api-id"
            coEvery { apiClientPort.fetchMatches(ProviderExternalId(Provider.LOLESPORTS, "lck-api-id")) } returns
                listOf(
                    scheduleEvent("m-started", state = "inProgress"),
                    scheduleEvent("m-finished", state = "completed"),
                    scheduleEvent("m-same", state = "inProgress"),
                    scheduleEvent("m-unknown", state = "completed"),
                )
            every { matchPollingDao.updateMatchStates(any()) } returns Unit

            service.syncMatchStates()

            verify(exactly = 1) {
                matchPollingDao.updateMatchStates(
                    mapOf("m-started" to MatchState.IN_PROGRESS, "m-finished" to MatchState.COMPLETED),
                )
            }
        }

    @Test
    fun `syncMatchStates does not call the api when there is nothing to poll`() =
        runBlocking {
            every { matchPollingDao.findMatchesToPoll(any()) } returns emptyList()

            service.syncMatchStates()

            coVerify(exactly = 0) { apiClientPort.fetchMatches(any()) }
            verify(exactly = 0) { matchPollingDao.updateMatchStates(any()) }
        }

    @Test
    fun `syncMatchStates does not write when no state changed`() =
        runBlocking {
            val league = league()
            every { matchPollingDao.findMatchesToPoll(any()) } returns
                listOf(MatchPollTarget("m-same", MatchState.UNSTARTED, league))
            every { externalIdLookupService.resolveLeague(league, Provider.LOLESPORTS) } returns "lck-api-id"
            coEvery { apiClientPort.fetchMatches(ProviderExternalId(Provider.LOLESPORTS, "lck-api-id")) } returns
                listOf(scheduleEvent("m-same", state = "unstarted"))

            service.syncMatchStates()

            verify(exactly = 0) { matchPollingDao.updateMatchStates(any()) }
        }
}
