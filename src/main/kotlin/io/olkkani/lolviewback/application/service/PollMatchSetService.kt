package io.olkkani.lolviewback.application.service

import io.github.oshai.kotlinlogging.KotlinLogging
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.GameResponse
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.SetState
import io.olkkani.lolviewback.adapter.outbound.persistence.ClubRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.MatchRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.MatchSetDao
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.MatchSetRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.LeagueKind
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Match
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchSet
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchState
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchType
import io.olkkani.lolviewback.adapter.outbound.persistence.projection.MatchParticipantClubProjection
import io.olkkani.lolviewback.adapter.outbound.persistence.projection.MatchSetProjection
import io.olkkani.lolviewback.application.outbound.LolApiClientPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.springframework.stereotype.Service

@Service
class PollMatchSetService(
    private val apiClientPort: LolApiClientPort,
    private val matchRepository: MatchRepository,
    private val matchSetRepository: MatchSetRepository,
    private val clubRepository: ClubRepository,
    private val matchSetDao: MatchSetDao,
) {
    private val log = KotlinLogging.logger {}

    suspend fun syncMatchSets() {
        val inProgressMatches =
            withContext(Dispatchers.IO) {
                matchRepository.findAllByMatchStateAndTournamentLeagueLeagueKind(MatchState.IN_PROGRESS, LeagueKind.REGULAR)
            }
        val matchDates = inProgressMatches.associate { it.id to it.startTime.toLocalDate() }
        val savedMatchSetsByMatchId: Map<Long, List<MatchSetProjection>> =
            matchSetDao
                .findWinCountsByMatchIdIn(inProgressMatches.map { it.id }, matchDates)
                .groupBy { it.matchId }
        val participantsByMatchId: Map<Long, List<MatchParticipantClubProjection>> =
            matchSetDao
                .findParticipantClubsByMatchIdIn(inProgressMatches.map { it.id })
                .groupBy { it.matchId }

        for (match in inProgressMatches) {
            try {
                syncMatchSet(
                    match,
                    savedMatchSetsByMatchId[match.id].orEmpty(),
                    participantsByMatchId[match.id].orEmpty(),
                )
            } catch (e: Exception) {
                log.error(e) { "Failed to sync match sets for match ${match.matchApiId}" }
            }
        }
    }

    private suspend fun syncMatchSet(
        match: Match,
        savedMatchSets: List<MatchSetProjection>,
        participants: List<MatchParticipantClubProjection>,
    ) {
        val apiInProgressSetResponse = apiClientPort.fetchMatchSet(match.matchApiId) ?: return
        val apiInProgressMatchData = apiInProgressSetResponse.match
        val apiMatchTeams = apiInProgressMatchData.teams
        val apiMatchSets = apiInProgressMatchData.games

        val savedCompletedGameCount = savedMatchSets.sumOf { it.wins }
        val newlyCompletedGames =
            apiMatchSets
                .filter { it.state == SetState.COMPLETED }
                .sortedBy { it.number }
                .drop(savedCompletedGameCount)

        if (newlyCompletedGames.isEmpty()) return

        val apiTeamA = apiMatchTeams.first()
        val apiTeamB = apiMatchTeams.last()
        // Teams come from match_participants, not match_sets: a team with no wins yet has no match_sets row.
        val teamAClubId =
            participants.find { it.abbreviation == apiTeamA.code }?.clubId
                ?: error("No saved club found for team ${apiTeamA.code} on match ${match.matchApiId}")
        val teamBClubId =
            participants.find { it.abbreviation == apiTeamB.code }?.clubId
                ?: error("No saved club found for team ${apiTeamB.code} on match ${match.matchApiId}")
        val teamASavedWins = savedMatchSets.find { it.clubId == teamAClubId }?.wins ?: 0
        val teamBSavedWins = savedMatchSets.find { it.clubId == teamBClubId }?.wins ?: 0

        val matchRef =
            withContext(Dispatchers.IO) {
                matchRepository.getReferenceById(match.id)
            }

        saveCompletedSets(
            match.matchApiId,
            matchRef,
            newlyCompletedGames,
            teamAClubId to apiTeamA.result.gameWins - teamASavedWins,
            teamBClubId to apiTeamB.result.gameWins - teamBSavedWins,
        )

        val winsToClinch = winsToClinchSeries(match.matchType)
        if (apiTeamA.result.gameWins >= winsToClinch || apiTeamB.result.gameWins >= winsToClinch) {
            matchRef.matchState = MatchState.COMPLETED
            withContext(Dispatchers.IO) {
                matchRepository.save(matchRef)
            }
        }
    }

    private suspend fun saveCompletedSets(
        matchApiId: String,
        matchRef: Match,
        newlyCompletedGames: List<GameResponse>,
        teamA: Pair<Long, Int>,
        teamB: Pair<Long, Int>,
    ) {
        val (teamAClubId, teamAGain) = teamA
        val (teamBClubId, teamBGain) = teamB

        // Distribute each team's newly-gained wins across the newly completed games,
        // in order, since the API only reports final win totals per team, not per game.
        var teamAWinsRemaining = teamAGain
        var teamBWinsRemaining = teamBGain

        for (apiCompletedGame in newlyCompletedGames) {
            val winningClubId =
                when {
                    teamAWinsRemaining > 0 -> {
                        teamAWinsRemaining--
                        teamAClubId
                    }

                    teamBWinsRemaining > 0 -> {
                        teamBWinsRemaining--
                        teamBClubId
                    }

                    else -> {
                        error(
                            "Could not determine winning team for completed game ${apiCompletedGame.id} on match $matchApiId",
                        )
                    }
                }

            val clubRef =
                withContext(Dispatchers.IO) {
                    clubRepository.getReferenceById(winningClubId)
                }

            matchSetRepository.save(
                MatchSet(
                    setApiId = apiCompletedGame.id,
                    setNumber = apiCompletedGame.number,
                    club = clubRef,
                    match = matchRef,
                ),
            )
        }
    }

    @Suppress("MagicNumber")
    private fun winsToClinchSeries(matchType: MatchType): Int =
        when (matchType) {
            MatchType.BO1 -> 1
            MatchType.BO2 -> 2
            MatchType.BO3 -> 2
            MatchType.BO5 -> 3
        }
}
