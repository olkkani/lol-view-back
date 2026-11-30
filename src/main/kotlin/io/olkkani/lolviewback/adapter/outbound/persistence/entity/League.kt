package io.olkkani.lolviewback.adapter.outbound.persistence.entity

import io.hypersistence.tsid.TSID
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table

@Entity
@Table(name = "leagues")
class League(
    @Id
    var id: Long = TSID.Factory.getTsid().toLong(),
    var leagueName: String,
    var logoUrl: String,
    var isActive: Boolean,

    @Enumerated(EnumType.STRING)
    var logoBackdrop: LogoBackdrop? = null,

    @Enumerated(EnumType.STRING)
    var leagueKind: LeagueKind = LeagueKind.REGULAR,
)

enum class LeagueKind { REGULAR, EVENT }