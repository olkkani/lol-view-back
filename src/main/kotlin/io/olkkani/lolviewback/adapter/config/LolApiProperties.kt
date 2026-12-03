package io.olkkani.lolviewback.adapter.config

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "lol-api")
data class LolApiProperties(
    val key: String,
    val url: Url,
) {
    data class Url(
        val tournament: String,
        val match: String,
        val sets: String,
    ) {
        init {
            requirePlaceholders("lol-api.url.tournament", tournament, "leagueId")
            requirePlaceholders("lol-api.url.match", match, "leagueId")
            requirePlaceholders("lol-api.url.sets", sets, "matchId")
        }
    }
}
