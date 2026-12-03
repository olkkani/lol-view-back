package io.olkkani.lolviewback.adapter.inbound.scheduler

import io.github.oshai.kotlinlogging.KotlinLogging
import io.olkkani.lolviewback.adapter.outbound.persistence.RefreshTokenRepository
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.LocalDateTime

@Component
class RefreshTokenCleanupScheduler(
    private val refreshTokenRepository: RefreshTokenRepository,
) {
    private val log = KotlinLogging.logger {}

    @Scheduled(cron = "0 0 3 * * *")
    fun cleanup() {
        try {
            val deletedCount = refreshTokenRepository.deleteAllExpiredBefore(LocalDateTime.now())
            log.info { "Deleted $deletedCount expired refresh tokens" }
        } catch (e: Exception) {
            log.error(e) { "Failed to clean up expired refresh tokens" }
        }
    }
}
