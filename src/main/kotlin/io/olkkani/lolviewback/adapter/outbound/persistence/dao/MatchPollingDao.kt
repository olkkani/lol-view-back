package io.olkkani.lolviewback.adapter.outbound.persistence.dao

import io.olkkani.lolviewback.adapter.outbound.persistence.entity.League
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.LeagueKind
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.LogoBackdrop
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Match
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchParticipant
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchState
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.MatchType
import org.jooq.DSLContext
import org.jooq.generated.Tables
import org.springframework.stereotype.Repository
import java.time.ZoneId
import java.time.ZonedDateTime

@Repository
class MatchPollingDao(
    private val dsl: DSLContext,
) {
    private val matches = Tables.MATCHES
    private val matchParticipants = Tables.MATCH_PARTICIPANTS
    private val tournaments = Tables.TOURNAMENTS
    private val leagues = Tables.LEAGUES

    /**
     * Inserts each match, skipping any whose match_api_id already exists
     * (ON CONFLICT DO NOTHING — a repeated poll of an already-saved match is
     * expected, not an error). Returns every Match for the given matchApiIds,
     * newly-inserted or pre-existing, each carrying its persisted id.
     */
    fun upsertMatches(matchesToSave: List<Match>): List<Match> {
        if (matchesToSave.isEmpty()) return emptyList()

        val tournamentById = matchesToSave.associate { it.matchApiId to it.tournament }

        val insert =
            dsl.insertInto(
                matches,
                matches.ID,
                matches.START_TIME,
                matches.MATCH_TYPE,
                matches.MATCH_STATE,
                matches.MATCH_LABEL,
                matches.MATCH_API_ID,
                matches.TOURNAMENT_ID,
            )
        matchesToSave.forEach { match ->
            insert.values(
                match.id,
                match.startTime.withZoneSameInstant(ZoneId.of("UTC")).toLocalDateTime(),
                match.matchType.name,
                match.matchState.name,
                match.matchLabel,
                match.matchApiId,
                match.tournament.id,
            )
        }
        insert
            .onConflict(matches.MATCH_API_ID)
            .doNothing()
            .execute()

        val apiIds = matchesToSave.map { it.matchApiId }
        return dsl
            .selectFrom(matches)
            .where(matches.MATCH_API_ID.`in`(apiIds))
            .fetch { record ->
                Match(
                    id = record.id!!,
                    startTime = record.startTime!!.atZone(ZoneId.of("UTC")),
                    matchType = MatchType.valueOf(record.matchType!!),
                    matchState = MatchState.valueOf(record.matchState!!),
                    matchLabel = record.matchLabel!!,
                    matchApiId = record.matchApiId!!,
                    tournament = tournamentById.getValue(record.matchApiId!!),
                )
            }
    }

    /**
     * Inserts each participant, skipping any whose (match_id, club_profile_id)
     * already exists. club_profile_id (not club_id) is the dedup key because
     * club_id is nullable and Postgres unique constraints do not deduplicate
     * NULLs against each other.
     */
    fun upsertParticipants(participants: List<MatchParticipant>) {
        if (participants.isEmpty()) return

        val insert =
            dsl.insertInto(
                matchParticipants,
                matchParticipants.ID,
                matchParticipants.MATCH_ID,
                matchParticipants.CLUB_ID,
                matchParticipants.CLUB_PROFILE_ID,
            )
        participants.forEach { participant ->
            insert.values(participant.id, participant.match.id, participant.club?.id, participant.clubProfile.id)
        }
        insert
            .onConflict(matchParticipants.MATCH_ID, matchParticipants.CLUB_PROFILE_ID)
            .doNothing()
            .execute()
    }

    /**
     * Deletes the TBD placeholder participant row for each given match, but only for a match
     * whose participant count is currently greater than 2 — the state that can only arise once
     * both real teams are confirmed alongside the leftover TBD row (every match format in this
     * domain is 2-team; see design doc). Leaves the TBD row untouched when only one real team
     * has been confirmed so far (count == 2), and is a no-op for a match with no TBD row at all
     * or one already cleaned up on a prior poll — safe to call unconditionally on every poll.
     */
    fun deleteStaleTbdParticipants(
        matchIds: List<Long>,
        tbdClubProfileId: Long,
    ) {
        if (matchIds.isEmpty()) return

        val mp2 = matchParticipants.`as`("mp2")
        dsl
            .deleteFrom(matchParticipants)
            .where(matchParticipants.MATCH_ID.`in`(matchIds))
            .and(matchParticipants.CLUB_PROFILE_ID.eq(tbdClubProfileId))
            .and(
                dsl
                    .selectCount()
                    .from(mp2)
                    .where(mp2.MATCH_ID.eq(matchParticipants.MATCH_ID))
                    .asField<Int>()
                    .gt(2),
            ).execute()
    }

    /**
     * Matches whose start_time has passed but are not yet COMPLETED — the ones whose
     * match_state may have moved on at the API since they were last saved. REGULAR leagues only.
     */
    fun findMatchesToPoll(now: ZonedDateTime): List<MatchPollTarget> =
        dsl
            .select(matches.MATCH_API_ID, matches.MATCH_STATE, leagues)
            .from(matches)
            .join(tournaments)
            .on(matches.TOURNAMENT_ID.eq(tournaments.ID))
            .join(leagues)
            .on(tournaments.LEAGUE_ID.eq(leagues.ID))
            .where(matches.START_TIME.le(now.withZoneSameInstant(ZoneId.of("UTC")).toLocalDateTime()))
            .and(matches.MATCH_STATE.ne(MatchState.COMPLETED.name))
            .and(leagues.LEAGUE_KIND.eq(LeagueKind.REGULAR.name))
            .fetch { record ->
                val league = record.value3()
                MatchPollTarget(
                    matchApiId = record.value1()!!,
                    matchState = MatchState.valueOf(record.value2()!!),
                    league =
                        League(
                            id = league.id,
                            leagueName = league.leagueName,
                            logoUrl = league.logoUrl,
                            isActive = league.isActive,
                            logoBackdrop = league.logoBackdrop?.let { LogoBackdrop.valueOf(it) },
                            leagueKind = LeagueKind.valueOf(league.leagueKind),
                        ),
                )
            }

    /** Sets start_time (stored as UTC) and, when [state] is not null, match_state. */
    fun updateSchedule(
        matchApiId: String,
        startTime: ZonedDateTime,
        state: MatchState?,
    ) {
        var update =
            dsl
                .update(matches)
                .set(matches.START_TIME, startTime.withZoneSameInstant(ZoneId.of("UTC")).toLocalDateTime())
        if (state != null) update = update.set(matches.MATCH_STATE, state.name)
        update.where(matches.MATCH_API_ID.eq(matchApiId)).execute()
    }

    /** Deletes the match's participants, then inserts [participants] (same-profile rows collapse to one). */
    fun replaceParticipants(
        matchId: Long,
        participants: List<MatchParticipant>,
    ) {
        dsl.deleteFrom(matchParticipants).where(matchParticipants.MATCH_ID.eq(matchId)).execute()
        upsertParticipants(participants)
    }

    /** Start times of EVENT-league matches not yet COMPLETED, with from <= start_time <= to. */
    fun findUnfinishedEventStartTimes(
        from: ZonedDateTime,
        to: ZonedDateTime,
    ): List<ZonedDateTime> =
        dsl
            .select(matches.START_TIME)
            .from(matches)
            .join(tournaments)
            .on(matches.TOURNAMENT_ID.eq(tournaments.ID))
            .join(leagues)
            .on(tournaments.LEAGUE_ID.eq(leagues.ID))
            .where(leagues.LEAGUE_KIND.eq(LeagueKind.EVENT.name))
            .and(matches.MATCH_STATE.ne(MatchState.COMPLETED.name))
            .and(
                matches.START_TIME.between(
                    from.withZoneSameInstant(ZoneId.of("UTC")).toLocalDateTime(),
                    to.withZoneSameInstant(ZoneId.of("UTC")).toLocalDateTime(),
                ),
            ).fetch { it.value1()!!.atZone(ZoneId.of("UTC")) }

    fun updateMatchStates(stateByMatchApiId: Map<String, MatchState>) {
        stateByMatchApiId.entries
            .groupBy({ it.value }, { it.key })
            .forEach { (state, matchApiIds) ->
                dsl
                    .update(matches)
                    .set(matches.MATCH_STATE, state.name)
                    .where(matches.MATCH_API_ID.`in`(matchApiIds))
                    .execute()
            }
    }
}

data class MatchPollTarget(
    val matchApiId: String,
    val matchState: MatchState,
    val league: League,
)
