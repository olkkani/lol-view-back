package io.olkkani.lolviewback.adapter.outbound.persistence.dao

import io.olkkani.lolviewback.adapter.outbound.persistence.entity.ClubProfile
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query


interface ClubProfileRepository : JpaRepository<ClubProfile, Long>{
    fun findByAbbreviation(abbreviation: String): ClubProfile?

    fun findFirstByClubIdOrderByEffectiveFromDesc(clubId: Long): ClubProfile?

    // LEFT JOIN is required: an implicit p.club.clubKind join would drop club-less profiles.
    @Query(
        """
        SELECT p FROM ClubProfile p
        LEFT JOIN p.club c
        WHERE p.abbreviation IN :abbreviations
        AND (c IS NULL OR c.clubKind <> io.olkkani.lolviewback.adapter.outbound.persistence.entity.ClubKind.EVENT)
        """,
    )
    fun findByAbbreviationIn(abbreviations: Collection<String>): List<ClubProfile>
}
