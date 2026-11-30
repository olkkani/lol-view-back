package io.olkkani.lolviewback.adapter.inbound.scheduler

import io.github.oshai.kotlinlogging.KotlinLogging
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.MatchPollingDao
import io.olkkani.lolviewback.application.service.NaverEventSyncService
import kotlinx.coroutines.runBlocking
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

@Component
class NaverEventSyncScheduler(
    private val naverEventSyncService: NaverEventSyncService,
    private val matchPollingDao: MatchPollingDao,
    private val nowProvider: () -> Instant = Instant::now,
) {

    private val log = KotlinLogging.logger {}

    // Keeps the two syncs from overlapping. Held around runBlocking: unlock must happen on the locking thread.
    private val syncLock = ReentrantLock()

    // The cron is overridable only so tests can disable it ("-"): the seeded Naver URL is the real one.
    @Scheduled(cron = "\${naver-sync.daily-cron:0 15 0 * * *}")
    fun syncDaily() {
        syncLock.withLock { sync(nowProvider()) }
    }

    @Scheduled(cron = "\${naver-sync.live-cron:0 */10 * * * *}")
    fun syncLive() {
        if (!syncLock.tryLock()) return
        try {
            val now = nowProvider()
            val recentUnfinished =
                matchPollingDao.findUnfinishedEventStartTimes(
                    now.minus(Duration.ofHours(24)).atZone(ZoneOffset.UTC),
                    now.atZone(ZoneOffset.UTC),
                )
            if (recentUnfinished.isNotEmpty()) sync(now)
        } catch (e: Exception) {
            log.error(e) { "Failed to check for live naver event matches" }
        } finally {
            syncLock.unlock()
        }
    }

    private fun sync(now: Instant) {
        log.info { "Starting naver event sync" }
        try {
            runBlocking {
                naverEventSyncService.sync(now)
            }
            log.info { "Finished naver event sync" }
        } catch (e: Exception) {
            log.error(e) { "Failed to sync naver events" }
        }
    }
}
