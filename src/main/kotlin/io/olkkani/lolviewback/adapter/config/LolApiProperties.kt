package io.olkkani.lolviewback.adapter.config

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "lol-api")
data class LolApiProperties(
    val key: String,
)
