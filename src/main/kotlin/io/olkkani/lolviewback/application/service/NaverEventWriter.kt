package io.olkkani.lolviewback.application.service

import io.github.oshai.kotlinlogging.KotlinLogging
import io.olkkani.lolviewback.adapter.outbound.client.naver.dto.NaverMatch
import io.olkkani.lolviewback.adapter.outbound.client.naver.dto.NaverTeam
import io.olkkani.lolviewback.adapter.outbound.client.naver.naverMatchState
import io.olkkani.lolviewback.adapter.outbound.persistence.ClubExternalIdRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.ClubRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.TournamentExternalIdRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.TournamentRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.ClubProfileRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.MatchPollingDao
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.MatchSetDao
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Club
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.ClubExternalId
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.ClubKind
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.ClubProfile
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.League
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Match
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchParticipant
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchState
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchType
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Provider
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Tournament
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.TournamentExternalId
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Transactional writes for [NaverEventSyncService]; a separate bean so @Transactional goes through the proxy.
 * JPA rows are saveAndFlush'ed because the jOOQ DAOs read and reference them in the same transaction.
 */
@Component
class NaverEventWriter(
    private val tournamentRepository: TournamentRepository,
    private val tournamentExternalIdRepository: TournamentExternalIdRepository,
    private val clubRepository: ClubRepository,
    private val clubProfileRepository: ClubProfileRepository,
    private val clubExternalIdRepository: ClubExternalIdRepository,
    private val matchPollingDao: MatchPollingDao,
    private val matchSetDao: MatchSetDao,
) {
    private val log = KotlinLogging.logger {}

    /** Finds the tournament for a Naver leagueId, creating it or widening its dates to cover [startDate]..[endDate]. */
    @Transactional
    fun saveTournament(
        league: League,
        naverLeagueId: String,
        startDate: LocalDate,
        endDate: LocalDate,
    ): Tournament {
        val mapping = tournamentExternalIdRepository.findByProviderAndExternalId(Provider.NAVER, naverLeagueId)
        if (mapping == null) {
            val tournament =
                tournamentRepository.saveAndFlush(
                    Tournament(tournamentName = naverLeagueId, startDate = startDate, endDate = endDate, league = league),
                )
            tournamentExternalIdRepository.saveAndFlush(
                TournamentExternalId(entityId = tournament.id, provider = Provider.NAVER, externalId = naverLeagueId),
            )
            return tournament
        }
        val tournament = tournamentRepository.findById(mapping.entityId).orElseThrow()
        if (startDate < tournament.startDate) tournament.startDate = startDate
        if (endDate > tournament.endDate) tournament.endDate = endDate
        return tournamentRepository.saveAndFlush(tournament)
    }

    /** Saves one match with its clubs, participants and (for RESULT) sets. */
    @Transactional
    fun saveMatch(
        tournament: Tournament,
        naverMatch: NaverMatch,
    ) {
        val homeTeam = requireNotNull(naverMatch.homeTeam) { "match ${naverMatch.gameId} has no homeTeam" }
        val awayTeam = requireNotNull(naverMatch.awayTeam) { "match ${naverMatch.gameId} has no awayTeam" }
        val matchType = MatchType.fromBestOfCount(naverMatch.maxMatchCount)
        val state = naverMatchState(naverMatch.matchStatus)
        if (state == null) {
            log.warn { "Unknown Naver matchStatus '${naverMatch.matchStatus}' for game ${naverMatch.gameId}; keeping saved state" }
        }

        val startTime = Instant.ofEpochMilli(naverMatch.startDate).atZone(ZoneOffset.UTC)
        val homeProfile = resolveProfile(homeTeam, startTime.toLocalDate())
        val awayProfile = resolveProfile(awayTeam, startTime.toLocalDate())

        val matchApiId = "NAVER:${naverMatch.gameId}"
        val match =
            matchPollingDao
                .upsertMatches(
                    listOf(
                        Match(
                            startTime = startTime,
                            matchType = matchType,
                            matchState = state ?: MatchState.UNSTARTED,
                            matchLabel = naverMatch.title ?: "",
                            matchApiId = matchApiId,
                            tournament = tournament,
                        ),
                    ),
                ).single()
        matchPollingDao.updateSchedule(matchApiId, startTime, state)
        matchPollingDao.replaceParticipants(
            match.id,
            listOf(homeProfile, awayProfile).map { MatchParticipant(match = match, club = it.club, clubProfile = it) },
        )

        if (naverMatch.matchStatus != RESULT_STATUS) return
        val winners =
            List(naverMatch.homeScore ?: 0) { homeProfile.club } + List(naverMatch.awayScore ?: 0) { awayProfile.club }
        matchSetDao.replaceSets(
            match.id,
            winners.filterNotNull().mapIndexed { index, club -> "$matchApiId:${index + 1}" to club.id },
        )
    }

    /** Canonical TBD profile for acronym TBD; otherwise the club mapped by teamId, created as an EVENT club if missing. */
    private fun resolveProfile(
        team: NaverTeam,
        matchDate: LocalDate,
    ): ClubProfile {
        if (team.nameEngAcronym == TBD_ABBREVIATION) {
            return clubProfileRepository.findByAbbreviation(TBD_ABBREVIATION)
                ?: error("Canonical TBD club_profiles row is missing")
        }

        val mapping = clubExternalIdRepository.findByProviderAndExternalId(Provider.NAVER, team.teamId)
        if (mapping == null) {
            val club = clubRepository.saveAndFlush(Club(isActive = true, clubKind = ClubKind.EVENT))
            val profile =
                clubProfileRepository.saveAndFlush(
                    ClubProfile(
                        clubName = team.nameEng,
                        abbreviation = team.nameEngAcronym,
                        logoUrl = team.imageUrl ?: "",
                        effectiveFrom = matchDate,
                        club = club,
                    ),
                )
            clubExternalIdRepository.saveAndFlush(
                ClubExternalId(entityId = club.id, provider = Provider.NAVER, externalId = team.teamId),
            )
            return profile
        }

        val profile =
            clubProfileRepository.findFirstByClubIdOrderByEffectiveFromDesc(mapping.entityId)
                ?: error("Club ${mapping.entityId} for Naver team ${team.teamId} has no profile")
        // effective_from must not be later than the team's earliest match, or that match shows no profile.
        if (matchDate < profile.effectiveFrom) {
            profile.effectiveFrom = matchDate
            return clubProfileRepository.saveAndFlush(profile)
        }
        return profile
    }

    private companion object {
        const val TBD_ABBREVIATION = "TBD"
        const val RESULT_STATUS = "RESULT"
    }
}
