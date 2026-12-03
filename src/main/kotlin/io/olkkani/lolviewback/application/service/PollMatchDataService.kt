package io.olkkani.lolviewback.application.service

import io.github.oshai.kotlinlogging.KotlinLogging
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.MatchApiState
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.MatchScheduleEvent
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.toEntity
import io.olkkani.lolviewback.adapter.outbound.client.sync.dto.toProfileEntity
import io.olkkani.lolviewback.adapter.outbound.persistence.TournamentRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.ClubProfileRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.MatchPollingDao
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.TournamentPollingDao
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.ClubProfile
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchParticipant
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchState
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Provider
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Tournament
import io.olkkani.lolviewback.application.outbound.LolApiClientPort
import io.olkkani.lolviewback.application.outbound.ProviderExternalId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.springframework.stereotype.Service
import java.time.ZonedDateTime

@Service
class PollMatchDataService(
    private val tournamentRepository: TournamentRepository,
    private val tournamentPollingDao: TournamentPollingDao,
    private val matchPollingDao: MatchPollingDao,
    private val clubProfileRepository: ClubProfileRepository,
    private val apiClientPort: LolApiClientPort,
    private val externalIdLookupService: ExternalIdLookupService,
) {
    private val log = KotlinLogging.logger {}

    suspend fun syncUpcomingMatches() {
        for (inProgressTournament in tournamentPollingDao.findInProgressTournaments()) {
            syncTournament(inProgressTournament)
        }
    }

    suspend fun syncMatchStates() {
        val targets = withContext(Dispatchers.IO) { matchPollingDao.findMatchesToPoll(ZonedDateTime.now()) }

        for (leagueTargets in targets.groupBy { it.league.id }.values) {
            val league = leagueTargets.first().league
            val lolesportsLeagueId =
                try {
                    externalIdLookupService.resolveLeague(league, Provider.LOLESPORTS)
                } catch (e: MissingExternalIdException) {
                    log.warn { "Skipping match state sync for league ${league.id} — ${e.message}" }
                    continue
                }

            val savedStateByApiId = leagueTargets.associate { it.matchApiId to it.matchState }
            val changedStates =
                apiClientPort
                    .fetchMatches(ProviderExternalId(Provider.LOLESPORTS, lolesportsLeagueId))
                    .mapNotNull { event ->
                        val savedState = savedStateByApiId[event.match.id] ?: return@mapNotNull null
                        val apiState = MatchState.fromState(event.state)
                        (event.match.id to apiState).takeIf { apiState != savedState }
                    }.toMap()
            if (changedStates.isEmpty()) continue

            withContext(Dispatchers.IO) { matchPollingDao.updateMatchStates(changedStates) }
        }
    }

    private suspend fun syncTournament(inProgressTournament: Tournament) {
        val lolesportsLeagueId =
            try {
                externalIdLookupService.resolveLeague(inProgressTournament.league, Provider.LOLESPORTS)
            } catch (e: MissingExternalIdException) {
                log.warn { "Skipping tournament ${inProgressTournament.id} — ${e.message}" }
                return
            }

        val unstartedMatches =
            apiClientPort
                .fetchMatches(ProviderExternalId(Provider.LOLESPORTS, lolesportsLeagueId))
                .filter { it.state == MatchApiState.UNSTARTED.toString() }
        if (unstartedMatches.isEmpty()) return

        val tournamentRef =
            withContext(Dispatchers.IO) {
                tournamentRepository.getReferenceById(inProgressTournament.id)
            }

        val savedMatches =
            withContext(Dispatchers.IO) {
                matchPollingDao.upsertMatches(unstartedMatches.map { it.toEntity(tournamentRef) })
            }
        val savedMatchByApiId = savedMatches.associateBy { it.matchApiId }

        val profilesByAbbreviation = resolveClubProfiles(unstartedMatches)

        val participants =
            unstartedMatches.flatMap { apiMatch ->
                val savedMatch = savedMatchByApiId.getValue(apiMatch.match.id)
                apiMatch.match.teams.map { team ->
                    val profile = profilesByAbbreviation.getValue(team.code)
                    MatchParticipant(match = savedMatch, club = profile.club, clubProfile = profile)
                }
            }

        withContext(Dispatchers.IO) {
            matchPollingDao.upsertParticipants(participants)
        }

        // Always attempt stale-TBD cleanup for this batch's matches, not just when the
        // batch itself contains a TBD-coded team: a match can have its LAST TBD slot
        // resolved in a poll whose batch has no TBD team anywhere (e.g. poll N-1 has
        // [T1, TBD], poll N has [T1, GEN] — GEN's confirmation leaves a stale TBD row
        // with no TBD-coded team in poll N's batch to trigger a delete). Look up the
        // canonical TBD profile directly, every call, regardless of profilesByAbbreviation.
        //
        // Failure-mode choice: unlike resolveClubProfiles' error(...) (which only runs
        // when a TBD team is ACTUALLY present in the batch, so failing loudly is safe —
        // that lookup is already required for correctness), this lookup now runs on
        // EVERY poll for EVERY tournament, including ones that never touch TBD at all.
        // Throwing here would take down sync entirely for such tournaments over a
        // best-effort cleanup step. Skipping cleanup on a missing/unreachable TBD row is
        // the safer failure mode: it degrades to "a stale TBD row waits for the next
        // poll where cleanup succeeds" instead of breaking sync outright.
        val tbdProfile =
            withContext(Dispatchers.IO) {
                clubProfileRepository.findByAbbreviation(TBD_ABBREVIATION)
            }
        if (tbdProfile == null) {
            log.warn { "Canonical TBD club_profiles row is missing — skipping stale TBD participant cleanup for this batch" }
        } else {
            withContext(Dispatchers.IO) {
                matchPollingDao.deleteStaleTbdParticipants(savedMatches.map { it.id }, tbdProfile.id)
            }
        }
    }

    /**
     * Resolves one [ClubProfile] per distinct team abbreviation across all matches in a
     * single batch: one lookup query, one insert for any missing profiles — instead of a
     * round trip per team per match. The API's "TBD" code (an undecided bracket slot) is
     * special-cased to always resolve to the single pre-seeded canonical TBD profile
     * (migration V1.8) rather than being treated as a new team to create — this guarantees
     * exactly one stable club_profile_id for every TBD slot, across all matches and polls.
     */
    private suspend fun resolveClubProfiles(matches: List<MatchScheduleEvent>): Map<String, ClubProfile> {
        val teamsByAbbreviation = matches.flatMap { it.match.teams }.associateBy { it.code }
        val realTeamAbbreviations = teamsByAbbreviation.keys - TBD_ABBREVIATION

        val existingProfiles =
            withContext(Dispatchers.IO) {
                clubProfileRepository.findByAbbreviationIn(realTeamAbbreviations)
            }.associateBy { it.abbreviation }

        val missingTeams = teamsByAbbreviation.filterKeys { it != TBD_ABBREVIATION && it !in existingProfiles }.values
        val newProfiles =
            if (missingTeams.isEmpty()) {
                emptyMap()
            } else {
                // TODO: New Club Alert
                withContext(Dispatchers.IO) {
                    clubProfileRepository.saveAll(missingTeams.map { it.toProfileEntity() })
                }.associateBy { it.abbreviation }
            }

        val resolved = existingProfiles + newProfiles
        if (TBD_ABBREVIATION !in teamsByAbbreviation) return resolved

        val tbdProfile =
            withContext(Dispatchers.IO) {
                clubProfileRepository.findByAbbreviation(TBD_ABBREVIATION)
            } ?: error("Canonical TBD club_profiles row is missing — migration V1.8 must have run")

        return resolved + (TBD_ABBREVIATION to tbdProfile)
    }

    private companion object {
        const val TBD_ABBREVIATION = "TBD"
    }
}
