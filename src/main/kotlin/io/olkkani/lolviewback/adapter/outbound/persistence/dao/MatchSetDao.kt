package io.olkkani.lolviewback.adapter.outbound.persistence.dao

import io.hypersistence.tsid.TSID
import io.olkkani.lolviewback.adapter.outbound.persistence.projection.MatchParticipantClubProjection
import io.olkkani.lolviewback.adapter.outbound.persistence.projection.MatchSetProjection
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.generated.Tables
import org.jooq.impl.DSL
import org.jooq.impl.DSL.count
import org.springframework.stereotype.Repository
import java.time.LocalDate

@Repository
class MatchSetDao(
    private val dsl: DSLContext,
) {
    private val matchSet = Tables.MATCH_SETS
    private val clubProfiles = Tables.CLUB_PROFILES

    /** Both teams of each match, from match_participants — present even before any set is won. */
    fun findParticipantClubsByMatchIdIn(matchIds: List<Long>): List<MatchParticipantClubProjection> {
        if (matchIds.isEmpty()) return emptyList()

        val participants = Tables.MATCH_PARTICIPANTS
        return dsl
            .select(participants.MATCH_ID, participants.CLUB_ID, clubProfiles.ABBREVIATION)
            .from(participants)
            .join(clubProfiles)
            .on(clubProfiles.ID.eq(participants.CLUB_PROFILE_ID))
            .where(participants.MATCH_ID.`in`(matchIds))
            .and(participants.CLUB_ID.isNotNull)
            .fetch { record ->
                MatchParticipantClubProjection(
                    matchId = requireNotNull(record.get(participants.MATCH_ID)),
                    clubId = requireNotNull(record.get(participants.CLUB_ID)),
                    abbreviation = record.get(clubProfiles.ABBREVIATION),
                )
            }
    }

    /** Deletes the match's sets, then inserts [sets] (`setApiId to winClubId`) numbered from 1. */
    fun replaceSets(
        matchId: Long,
        sets: List<Pair<String, Long>>,
    ) {
        dsl.deleteFrom(matchSet).where(matchSet.MATCH_ID.eq(matchId)).execute()
        if (sets.isEmpty()) return

        val insert =
            dsl.insertInto(
                matchSet,
                matchSet.ID,
                matchSet.SET_API_ID,
                matchSet.SET_NUMBER,
                matchSet.SET_WIN_CLUB_ID,
                matchSet.MATCH_ID,
            )
        sets.forEachIndexed { index, (setApiId, winClubId) ->
            insert.values(TSID.Factory.getTsid().toLong(), setApiId, index + 1, winClubId, matchId)
        }
        insert.execute()
    }

    fun findWinCountsByMatchIdIn(
        matchIds: List<Long>,
        matchDates: Map<Long, LocalDate>,
    ): List<MatchSetProjection> {
        if (matchIds.isEmpty() || matchDates.isEmpty()) return emptyList()

        val winsField: Field<Int> = count().`as`("wins")
        val matchDateEntries = matchDates.entries.toList()
        val firstEntry = matchDateEntries.first()
        var caseStep = DSL.choose(matchSet.MATCH_ID).`when`(firstEntry.key, DSL.`val`(firstEntry.value))
        for (entry in matchDateEntries.drop(1)) {
            caseStep = caseStep.`when`(entry.key, DSL.`val`(entry.value))
        }
        val matchDate = caseStep.otherwise(DSL.inline(null as LocalDate?))

        return dsl
            .select(
                matchSet.MATCH_ID,
                matchSet.SET_WIN_CLUB_ID,
                clubProfiles.ABBREVIATION,
                winsField,
            ).from(matchSet)
            .leftJoin(clubProfiles)
            .on(
                clubProfiles.CLUB_ID
                    .eq(matchSet.SET_WIN_CLUB_ID)
                    .and(clubProfiles.EFFECTIVE_FROM.le(matchDate))
                    .and(clubProfiles.EFFECTIVE_TO.isNull.or(clubProfiles.EFFECTIVE_TO.gt(matchDate))),
            ).where(matchSet.MATCH_ID.`in`(matchIds))
            .groupBy(matchSet.MATCH_ID, matchSet.SET_WIN_CLUB_ID, clubProfiles.ABBREVIATION)
            .fetch { record ->
                MatchSetProjection(
                    matchId = requireNotNull(record.get(matchSet.MATCH_ID)),
                    clubId = requireNotNull(record.get(matchSet.SET_WIN_CLUB_ID)),
                    abbreviation = record.get(clubProfiles.ABBREVIATION),
                    wins = requireNotNull(record.get(winsField)),
                )
            }
    }
}
