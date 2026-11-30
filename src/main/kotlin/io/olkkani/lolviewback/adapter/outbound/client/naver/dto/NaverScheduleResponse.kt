package io.olkkani.lolviewback.adapter.outbound.client.naver.dto

import com.fasterxml.jackson.annotation.JsonIgnoreProperties

@JsonIgnoreProperties(ignoreUnknown = true)
data class NaverScheduleResponse(
    val code: Int,
    val content: NaverSchedule?,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class NaverSchedule(
    val teams: List<NaverTeam>,
    val matches: List<NaverMatch>,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class NaverTeam(
    val teamId: String,
    val nameEng: String,
    val nameEngAcronym: String,
    val imageUrl: String?,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class NaverMatch(
    val gameId: String,
    val leagueId: String,
    val startDate: Long,
    val matchStatus: String,
    val title: String?,
    val homeScore: Int?,
    val awayScore: Int?,
    val maxMatchCount: Int,
    val homeTeam: NaverTeam?,
    val awayTeam: NaverTeam?,
)
