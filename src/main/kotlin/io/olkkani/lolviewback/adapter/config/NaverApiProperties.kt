package io.olkkani.lolviewback.adapter.config

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "naver-api")
data class NaverApiProperties(
    val url: Url,
) {
    data class Url(
        val scheduleMonth: String,
    ) {
        init {
            requirePlaceholders("naver-api.url.schedule-month", scheduleMonth, "month", "topLeagueId")
        }
    }
}
