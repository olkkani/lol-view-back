package io.olkkani.lolviewback.adapter.inbound.scheduler

import io.olkkani.lolviewback.application.service.PollMatchSetService
import kotlinx.coroutines.runBlocking
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
class MatchSetSyncScheduler(
    private val pollMatchSetService: PollMatchSetService,
) {
    private val log = KotlinLogging.logger {}

    @Scheduled(fixedRate = 5 * 60 * 1000)
    fun syncMatchSet() {
        log.info { "Starting match set sync" }
        try {
            runBlocking {
                pollMatchSetService.syncMatchSets()
            }
            log.info { "Finished match set sync" }
        } catch (e: Exception) {
            log.error(e) { "Failed to sync match sets" }
        }
    }
}
