package io.olkkani.lolviewback.application.service

import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.olkkani.lolviewback.ContextTest
import io.olkkani.lolviewback.adapter.outbound.client.naver.NaverEsportsApiClient
import io.olkkani.lolviewback.adapter.outbound.client.naver.dto.NaverMatch
import io.olkkani.lolviewback.adapter.outbound.client.naver.dto.NaverSchedule
import io.olkkani.lolviewback.adapter.outbound.client.naver.dto.NaverScheduleResponse
import io.olkkani.lolviewback.adapter.outbound.client.naver.dto.NaverTeam
import io.olkkani.lolviewback.adapter.outbound.persistence.ClubExternalIdRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.ClubRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.LeagueExternalIdRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.LeagueRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.MatchParticipantRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.MatchRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.TournamentExternalIdRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.TournamentRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.ClubProfileRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.MatchSetDao
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.MatchSetRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.ClubKind
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.ClubProfile
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.League
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.LeagueExternalId
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.LeagueKind
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchState
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchType
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Provider
import kotlinx.coroutines.runBlocking
import org.jooq.DSLContext
import org.jooq.generated.Tables
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID

/** Real DB, only the Naver HTTP client mocked. No test-level transaction: writer boundaries must hold on their own. */
@SpringBootTest
@ContextTest
@Import(NaverEventSyncServiceIntegrationTest.MockClientConfig::class)
class NaverEventSyncServiceIntegrationTest {
    @TestConfiguration
    class MockClientConfig {
        @Bean
        @Primary
        fun naverEsportsApiClient(): NaverEsportsApiClient = mockk()
    }

    @Autowired lateinit var service: NaverEventSyncService

    @Autowired lateinit var client: NaverEsportsApiClient

    @Autowired lateinit var leagueRepository: LeagueRepository

    @Autowired lateinit var leagueExternalIdRepository: LeagueExternalIdRepository

    @Autowired lateinit var tournamentRepository: TournamentRepository

    @Autowired lateinit var tournamentExternalIdRepository: TournamentExternalIdRepository

    @Autowired lateinit var clubRepository: ClubRepository

    @Autowired lateinit var clubExternalIdRepository: ClubExternalIdRepository

    @Autowired lateinit var clubProfileRepository: ClubProfileRepository

    @Autowired lateinit var matchRepository: MatchRepository

    @Autowired lateinit var matchParticipantRepository: MatchParticipantRepository

    @Autowired lateinit var matchSetRepository: MatchSetRepository

    @Autowired lateinit var matchSetDao: MatchSetDao

    @Autowired lateinit var dsl: DSLContext

    private val kst = ZoneId.of("Asia/Seoul")
    private val now = Instant.parse("2026-11-10T00:00:00Z")
    private val key = UUID.randomUUID().toString().take(8)
    private val topLeagueId = "top-$key"

    @BeforeEach
    fun setUp() {
        clearMocks(client)
        coEvery { client.fetchMonth(any(), any()) } returns NaverSchedule(emptyList(), emptyList())
        if (clubProfileRepository.findByAbbreviation(TBD) == null) {
            clubProfileRepository.save(
                ClubProfile(clubName = TBD, abbreviation = TBD, logoUrl = "", effectiveFrom = LocalDate.of(2000, 1, 1)),
            )
        }
        eventLeague(topLeagueId)
    }

    @Test
    fun `inserts event clubs and matches`() {
        val schedule = fixture()
        coEvery { client.fetchMonth(topLeagueId, YearMonth.of(2026, 11)) } returns schedule

        sync(now)

        for (team in schedule.teams) {
            val mapping = clubExternalIdRepository.findByProviderAndExternalId(Provider.NAVER, team.teamId)!!
            val club = clubRepository.findById(mapping.entityId).orElseThrow()
            assertEquals(ClubKind.EVENT, club.clubKind)
            assertEquals(true, club.isActive)
            val profile = clubProfileRepository.findFirstByClubIdOrderByEffectiveFromDesc(club.id)!!
            assertEquals(team.nameEng, profile.clubName)
            assertEquals(team.nameEngAcronym, profile.abbreviation)
            assertEquals(team.imageUrl ?: "", profile.logoUrl)
        }
        assertEquals(22, schedule.matches.count { matchRepository.findByMatchApiId("NAVER:${it.gameId}") != null })
        val first = matchRepository.findByMatchApiId("NAVER:2026112217iI9fofC0696lol")!!
        assertEquals(MatchType.BO2, first.matchType)
        assertEquals(MatchState.COMPLETED, first.matchState)
        val tournamentMapping = tournamentExternalIdRepository.findByProviderAndExternalId(Provider.NAVER, "chzzkcup_2026")!!
        assertEquals(tournamentMapping.entityId, first.tournament.id)
    }

    @Test
    fun `second run inserts nothing`() {
        coEvery { client.fetchMonth(topLeagueId, YearMonth.of(2026, 11)) } returns fixture()
        sync(now)
        val before = rowCounts()

        sync(now)

        assertEquals(before, rowCounts())
    }

    @Test
    fun `score correction replaces sets`() {
        val (a, b) = teams("A", "B")
        stub(match("score", home = a, away = b, homeScore = 2, awayScore = 0))
        sync(now)
        stub(match("score", home = a, away = b, homeScore = 1, awayScore = 1))

        sync(now)

        val sets = setsOf("score")
        assertEquals(2, sets.size)
        assertEquals(
            listOf(1, 1),
            sets
                .groupingBy { it.setWinClubId }
                .eachCount()
                .values
                .toList(),
        )
        assertEquals(listOf("NAVER:g-$key-score:1", "NAVER:g-$key-score:2"), sets.sortedBy { it.setNumber }.map { it.setApiId })
    }

    @Test
    fun `updates start time and state`() {
        val (a, b) = teams("A", "B")
        stub(match("move", home = a, away = b, status = "BEFORE", start = Instant.parse("2026-11-12T08:00:00Z")))
        sync(now)
        assertEquals(MatchState.UNSTARTED, matchOf("move").matchState)
        val moved = Instant.parse("2026-11-13T09:30:00Z")
        stub(match("move", home = a, away = b, status = "RESULT", start = moved, homeScore = 1, awayScore = 0))

        sync(now)

        val match = matchOf("move")
        assertEquals(MatchState.COMPLETED, match.matchState)
        assertEquals(moved, match.startTime.toInstant())
    }

    @Test
    fun `TBD replaced by real team`() {
        val (a, b) = teams("A", "B")
        val tbd = NaverTeam(teamId = "tbd-$key", nameEng = "TBD", nameEngAcronym = TBD, imageUrl = null)
        stub(match("tbd", home = a, away = tbd, status = "BEFORE"))
        sync(now)
        assertEquals(setOf(a.nameEngAcronym, TBD), participantAbbreviations("tbd"))
        stub(match("tbd", home = a, away = b, status = "BEFORE"))

        sync(now)

        assertEquals(setOf(a.nameEngAcronym, b.nameEngAcronym), participantAbbreviations("tbd"))
        assertEquals(1, clubProfileRepository.findAll().count { it.abbreviation == TBD })
        assertNull(clubExternalIdRepository.findByProviderAndExternalId(Provider.NAVER, tbd.teamId))
    }

    @Test
    fun `two TBD sides collapse to one participant`() {
        val tbd = NaverTeam(teamId = "tbd-$key", nameEng = "TBD", nameEngAcronym = TBD, imageUrl = null)
        stub(match("tbd2", home = tbd, away = tbd, status = "BEFORE"))

        sync(now)

        assertEquals(setOf(TBD), participantAbbreviations("tbd2"))
        assertEquals(1, participantsOf("tbd2").size)
    }

    @Test
    fun `unknown status keeps saved state and processes the rest`() {
        val (a, b) = teams("A", "B")
        stub(match("known", home = a, away = b, homeScore = 1, awayScore = 0))
        sync(now)
        stub(
            match("known", home = a, away = b, status = "LIVE_SOMETHING"),
            match("fresh", home = a, away = b, status = "LIVE_SOMETHING"),
            match("next", home = b, away = a, status = "BEFORE"),
        )

        sync(now)

        assertEquals(MatchState.COMPLETED, matchOf("known").matchState)
        assertEquals(1, setsOf("known").size)
        assertEquals(MatchState.UNSTARTED, matchOf("fresh").matchState)
        assertEquals(MatchState.UNSTARTED, matchOf("next").matchState)
    }

    @Test
    fun `earlier match moves effective_from back`() {
        val (a, b) = teams("A", "B")
        val late = match("late", home = a, away = b, start = Instant.parse("2026-11-20T10:00:00Z"), homeScore = 1, awayScore = 0)
        stub(late)
        sync(now)
        val early = match("early", home = a, away = b, start = Instant.parse("2026-11-03T10:00:00Z"), homeScore = 1, awayScore = 0)
        stub(late, early)

        sync(now)

        val earlyMatch = matchOf("early")
        val wins = matchSetDao.findWinCountsByMatchIdIn(listOf(earlyMatch.id), mapOf(earlyMatch.id to LocalDate.of(2026, 11, 3)))
        assertEquals(1, wins.size)
        assertEquals(a.nameEngAcronym, wins.single().abbreviation)
    }

    @Test
    fun `bad match is skipped`() {
        val (a, b) = teams("A", "B")
        stub(
            match("nohome", home = null, away = b),
            match("bo7", home = a, away = b, maxMatchCount = 7),
            match("good", home = a, away = b, homeScore = 2, awayScore = 1),
        )

        sync(now)

        assertNull(matchRepository.findByMatchApiId("NAVER:g-$key-nohome"))
        assertNull(matchRepository.findByMatchApiId("NAVER:g-$key-bo7"))
        assertEquals(3, setsOf("good").size)
    }

    @Test
    fun `result with TBD side or 0-0`() {
        val (a, b) = teams("A", "B")
        val tbd = NaverTeam(teamId = "tbd-$key", nameEng = "TBD", nameEngAcronym = TBD, imageUrl = null)
        stub(
            match("halftbd", home = a, away = tbd, homeScore = 1, awayScore = 1),
            match("nil", home = a, away = b, homeScore = 0, awayScore = 0),
            match("nulls", home = a, away = b, homeScore = null, awayScore = null),
        )

        sync(now)

        val aClubId = clubExternalIdRepository.findByProviderAndExternalId(Provider.NAVER, a.teamId)!!.entityId
        assertEquals(listOf(aClubId), setsOf("halftbd").map { it.setWinClubId })
        assertEquals(0, setsOf("nil").size)
        assertEquals(0, setsOf("nulls").size)
        assertEquals(MatchState.COMPLETED, matchOf("nil").matchState)
    }

    @Test
    fun `failing league does not stop others and empty response deletes nothing`() {
        val failingTop = "fail-$key"
        eventLeague(failingTop)
        coEvery { client.fetchMonth(failingTop, any()) } throws IllegalStateException("boom")
        val (a, b) = teams("A", "B")
        stub(match("keep", home = a, away = b, homeScore = 1, awayScore = 0))

        sync(now)

        assertEquals(1, setsOf("keep").size)
        stub()
        sync(now)
        assertNotNull(matchRepository.findByMatchApiId("NAVER:g-$key-keep"))
        assertEquals(2, participantsOf("keep").size)
        assertEquals(1, setsOf("keep").size)
    }

    @Test
    fun `past unfinished match within 24h adds its KST month`() {
        val (a, b) = teams("A", "B")
        stub(match("late-night", home = a, away = b, status = "BEFORE", start = Instant.parse("2026-11-30T14:00:00Z")))
        sync(Instant.parse("2026-11-15T00:00:00Z"))
        val months = mutableListOf<YearMonth>()
        coEvery { client.fetchMonth(topLeagueId, capture(months)) } returns NaverSchedule(emptyList(), emptyList())

        sync(Instant.parse("2026-11-30T15:30:00Z"))

        assertEquals(setOf(YearMonth.of(2026, 11), YearMonth.of(2026, 12), YearMonth.of(2027, 1)), months.toSet())
    }

    @Test
    fun `past unfinished match older than 24h does not add its month`() {
        val (a, b) = teams("A", "B")
        stub(
            match("stale", home = a, away = b, status = "BEFORE", start = Instant.parse("2025-11-29T15:00:00Z")),
            now = Instant.parse("2025-11-15T00:00:00Z"),
        )
        sync(Instant.parse("2025-11-15T00:00:00Z"))
        assertNotNull(matchRepository.findByMatchApiId("NAVER:g-$key-stale"))
        val months = mutableListOf<YearMonth>()
        coEvery { client.fetchMonth(topLeagueId, capture(months)) } returns NaverSchedule(emptyList(), emptyList())

        sync(Instant.parse("2025-11-30T15:30:00Z"))

        assertEquals(setOf(YearMonth.of(2025, 12), YearMonth.of(2026, 1)), months.toSet())
    }

    @Test
    fun `REGULAR league with a NAVER mapping is not fetched and inserts nothing`() {
        val regularTop = "regular-$key"
        naverLeague(regularTop, LeagueKind.REGULAR)
        val (a, b) = teams("A", "B")
        coEvery { client.fetchMonth(regularTop, any()) } returns
            NaverSchedule(emptyList(), listOf(match("regular", home = a, away = b, homeScore = 2, awayScore = 0)))
        val before = rowCounts()

        sync(now)

        coVerify(exactly = 0) { client.fetchMonth(regularTop, any()) }
        assertEquals(before, rowCounts())
    }

    private fun sync(at: Instant) = runBlocking { service.sync(at) }

    private fun eventLeague(top: String) = naverLeague(top, LeagueKind.EVENT)

    private fun naverLeague(
        top: String,
        kind: LeagueKind,
    ) {
        val league = leagueRepository.save(League(leagueName = "naver-$top", logoUrl = "", isActive = true, leagueKind = kind))
        leagueExternalIdRepository.save(LeagueExternalId(entityId = league.id, provider = Provider.NAVER, externalId = top))
    }

    private fun fixture(): NaverSchedule =
        JsonMapper
            .builder()
            .findAndAddModules()
            .build()
            .readValue(javaClass.getResource("/naver/schedule-month.json")!!.readText(), NaverScheduleResponse::class.java)
            .content!!

    private fun teams(vararg names: String) =
        names.map { NaverTeam(teamId = "t-$key-$it", nameEng = "Team $it $key", nameEngAcronym = "$it$key", imageUrl = null) }

    private fun match(
        name: String,
        home: NaverTeam?,
        away: NaverTeam?,
        status: String = "RESULT",
        start: Instant = Instant.parse("2026-11-12T08:00:00Z"),
        homeScore: Int? = null,
        awayScore: Int? = null,
        maxMatchCount: Int = 3,
    ) = NaverMatch(
        gameId = "g-$key-$name",
        leagueId = "season-$key",
        startDate = start.toEpochMilli(),
        matchStatus = status,
        title = "title $name",
        homeScore = homeScore,
        awayScore = awayScore,
        maxMatchCount = maxMatchCount,
        homeTeam = home,
        awayTeam = away,
    )

    /** Serves each match only in its own KST month, like the real API. */
    private fun stub(
        vararg matches: NaverMatch,
        now: Instant = this.now,
    ) {
        val months = matches.groupBy { YearMonth.from(Instant.ofEpochMilli(it.startDate).atZone(kst)) }
        val requested = YearMonth.from(now.atZone(kst)).let { listOf(it, it.plusMonths(1)) } + months.keys
        for (month in requested) {
            coEvery { client.fetchMonth(topLeagueId, month) } returns NaverSchedule(emptyList(), months[month].orEmpty())
        }
    }

    private fun matchOf(name: String) = matchRepository.findByMatchApiId("NAVER:g-$key-$name")!!

    private fun setsOf(name: String) =
        dsl
            .selectFrom(Tables.MATCH_SETS)
            .where(Tables.MATCH_SETS.MATCH_ID.eq(matchOf(name).id))
            .fetch()
            .toList()

    private fun participantsOf(name: String) =
        dsl
            .selectFrom(Tables.MATCH_PARTICIPANTS)
            .where(Tables.MATCH_PARTICIPANTS.MATCH_ID.eq(matchOf(name).id))
            .fetch()
            .toList()

    private fun participantAbbreviations(name: String) =
        participantsOf(name).map { clubProfileRepository.findById(it.clubProfileId!!).orElseThrow().abbreviation }.toSet()

    private fun rowCounts() =
        listOf(
            clubRepository.count(),
            clubProfileRepository.count(),
            clubExternalIdRepository.count(),
            tournamentRepository.count(),
            tournamentExternalIdRepository.count(),
            matchRepository.count(),
            matchParticipantRepository.count(),
            matchSetRepository.count(),
        )

    private companion object {
        const val TBD = "TBD"
    }
}
