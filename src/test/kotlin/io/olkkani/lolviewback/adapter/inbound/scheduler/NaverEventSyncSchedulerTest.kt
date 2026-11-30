package io.olkkani.lolviewback.adapter.inbound.scheduler

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.olkkani.lolviewback.adapter.outbound.persistence.dao.MatchPollingDao
import io.olkkani.lolviewback.application.service.NaverEventSyncService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@Timeout(30)
class NaverEventSyncSchedulerTest {
    private val now = Instant.parse("2026-11-30T03:00:00Z")
    private val service = mockk<NaverEventSyncService>()
    private val dao = mockk<MatchPollingDao>()
    private val scheduler = NaverEventSyncScheduler(service, dao) { now }

    private fun unfinishedMatches(exist: Boolean) {
        val from = now.minusSeconds(24 * 60 * 60).atZone(ZoneOffset.UTC)
        every { dao.findUnfinishedEventStartTimes(from, now.atZone(ZoneOffset.UTC)) } returns
            if (exist) listOf(from) else emptyList()
    }

    @Test
    fun `daily always syncs`() {
        coEvery { service.sync(now) } returns Unit

        scheduler.syncDaily()

        coVerify(exactly = 1) { service.sync(now) }
    }

    @Test
    fun `live does not sync without a recent unfinished event match`() {
        unfinishedMatches(false)

        scheduler.syncLive()

        coVerify(exactly = 0) { service.sync(any()) }
    }

    @Test
    fun `live syncs once with a recent unfinished event match`() {
        unfinishedMatches(true)
        coEvery { service.sync(now) } returns Unit

        scheduler.syncLive()

        coVerify(exactly = 1) { service.sync(now) }
    }

    @Test
    fun `exceptions do not propagate and the lock is released`() {
        unfinishedMatches(true)
        coEvery { service.sync(now) } throws RuntimeException("boom")

        scheduler.syncDaily()
        scheduler.syncLive()
        // Another thread: a leaked reentrant lock would still let this thread back in.
        val other = thread(isDaemon = true) { scheduler.syncDaily() }
        other.join(5_000)

        assertFalse(other.isAlive)
        coVerify(exactly = 3) { service.sync(now) }
    }

    @Test
    fun `live does not propagate a query exception`() {
        every { dao.findUnfinishedEventStartTimes(any(), any()) } throws RuntimeException("db down")

        scheduler.syncLive()

        coVerify(exactly = 0) { service.sync(any()) }
    }

    @Test
    fun `while a sync runs, live skips and daily waits for it`() {
        unfinishedMatches(true)
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val calls = AtomicInteger()
        val running = AtomicInteger()
        val maxRunning = AtomicInteger()
        coEvery { service.sync(now) } coAnswers {
            maxRunning.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            if (calls.incrementAndGet() == 1) {
                firstEntered.countDown()
                releaseFirst.await(10, TimeUnit.SECONDS)
            }
            running.decrementAndGet()
        }

        val first = thread(isDaemon = true) { scheduler.syncDaily() }
        try {
            assertTrue(firstEntered.await(5, TimeUnit.SECONDS))

            val live = thread(isDaemon = true) { scheduler.syncLive() }
            live.join(5_000)
            assertFalse(live.isAlive, "live must skip, not wait")
            assertEquals(1, calls.get())

            val daily = thread(isDaemon = true) { scheduler.syncDaily() }
            // Wait until daily is parked on the lock (or has wrongly finished).
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (daily.state != Thread.State.WAITING && daily.isAlive && System.nanoTime() < deadline) {
                Thread.onSpinWait()
            }
            assertEquals(Thread.State.WAITING, daily.state)
            assertEquals(1, calls.get())

            releaseFirst.countDown()
            daily.join(5_000)
            assertFalse(daily.isAlive)
        } finally {
            releaseFirst.countDown()
        }
        first.join(5_000)

        assertEquals(2, calls.get())
        assertEquals(1, maxRunning.get())
    }
}
