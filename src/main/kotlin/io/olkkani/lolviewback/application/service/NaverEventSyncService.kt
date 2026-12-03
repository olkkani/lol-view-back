package io.olkkani.lolviewback.application.service

import io.github.oshai.kotlinlogging.KotlinLogging
import io.olkkani.lolviewback.adapter.outbound.client.naver.NaverEsportsApiClient
import io.olkkani.lolviewback.adapter.outbound.persistence.LeagueRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.MatchPollingDao
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.League
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.LeagueKind
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Provider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.springframework.stereotype.Service
import java.time.Duration
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset

/** Pulls event matches from the Naver monthly schedule for every active EVENT league with a NAVER mapping. */
@Service
class NaverEventSyncService(
    private val leagueRepository: LeagueRepository,
    private val externalIdLookupService: ExternalIdLookupService,
    private val matchPollingDao: MatchPollingDao,
    private val apiClient: NaverEsportsApiClient,
    private val writer: NaverEventWriter,
) {
    private val log = KotlinLogging.logger {}

    suspend fun sync(now: Instant = Instant.now()) {
        val leagues = withContext(Dispatchers.IO) { leagueRepository.findByIsActiveTrue() }
        val topLeagueIdByLeagueId =
            withContext(Dispatchers.IO) { externalIdLookupService.resolveAllLeagues(leagues, Provider.NAVER) }
        if (topLeagueIdByLeagueId.isEmpty()) return

        val months = monthsToFetch(now)
        for (league in leagues) {
            val topLeagueId = topLeagueIdByLeagueId[league.id] ?: continue
            if (league.leagueKind != LeagueKind.EVENT) {
                log.warn { "Skipping league ${league.id}: it has a NAVER mapping but league_kind=${league.leagueKind}" }
                continue
            }
            try {
                syncLeague(league, topLeagueId, months)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error(e) { "Naver sync failed for league ${league.id} (topLeagueId=$topLeagueId)" }
            }
        }
    }

    /** This and next KST month, plus the KST month of any unfinished EVENT match that started in the last 24h. */
    private suspend fun monthsToFetch(now: Instant): Set<YearMonth> {
        val current = YearMonth.from(now.atZone(KST))
        val recentUnfinished =
            withContext(Dispatchers.IO) {
                matchPollingDao.findUnfinishedEventStartTimes(
                    now.minus(Duration.ofHours(24)).atZone(ZoneOffset.UTC),
                    now.atZone(ZoneOffset.UTC),
                )
            }
        return setOf(current, current.plusMonths(1)) + recentUnfinished.map { YearMonth.from(it.withZoneSameInstant(KST)) }
    }

    private suspend fun syncLeague(
        league: League,
        topLeagueId: String,
        months: Set<YearMonth>,
    ) {
        val matches = months.flatMap { apiClient.fetchMonth(topLeagueId, it).matches }
        if (matches.isEmpty()) {
            log.warn { "Naver returned no matches for league ${league.id} (topLeagueId=$topLeagueId) in $months" }
            return
        }

        for ((naverLeagueId, seasonMatches) in matches.groupBy { it.leagueId }) {
            val dates = seasonMatches.map { Instant.ofEpochMilli(it.startDate).atZone(KST).toLocalDate() }
            val tournament =
                withContext(Dispatchers.IO) {
                    writer.saveTournament(league, naverLeagueId, dates.min(), dates.max())
                }
            for (match in seasonMatches) {
                try {
                    withContext(Dispatchers.IO) { writer.saveMatch(tournament, match) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.error(e) { "Skipping Naver game ${match.gameId}" }
                }
            }
        }
    }

    private companion object {
        val KST: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
