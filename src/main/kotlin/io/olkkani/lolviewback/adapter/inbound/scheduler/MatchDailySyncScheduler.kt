package io.olkkani.lolviewback.adapter.inbound.scheduler

import io.github.oshai.kotlinlogging.KotlinLogging
import io.olkkani.lolviewback.application.service.PollMatchDataService
import kotlinx.coroutines.runBlocking
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
class MatchDailySyncScheduler(
    private val pollMatchDataService: PollMatchDataService,
) {
    private val log = KotlinLogging.logger {}

    @Scheduled(cron = "0 5 0 * * *")
    fun syncUpcomingMatches() {
        log.info { "Starting daily match sync" }
        try {
            runBlocking {
                pollMatchDataService.syncUpcomingMatches()
            }
            log.info { "Finished daily match sync" }
        } catch (e: Exception) {
            log.error(e) { "Failed to sync upcoming matches" }
        }
    }
}
