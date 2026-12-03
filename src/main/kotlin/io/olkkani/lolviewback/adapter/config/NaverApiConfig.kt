package io.olkkani.lolviewback.adapter.config

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Configuration

@Configuration
@EnableConfigurationProperties(NaverApiProperties::class)
class NaverApiConfig
