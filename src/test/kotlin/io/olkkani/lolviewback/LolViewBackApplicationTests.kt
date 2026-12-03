package io.olkkani.lolviewback

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.scheduling.config.ScheduledTaskHolder

@SpringBootTest
@ContextTest
class LolViewBackApplicationTests {
    @Autowired
    lateinit var environment: Environment

    @Autowired
    lateinit var scheduledTaskHolder: ScheduledTaskHolder

    @Test
    fun contextLoads() {
        // passes if the Spring context starts
    }

    // The seeded Naver URL is real, so these cron jobs must never fire during a test run.
    @Test
    fun `naver cron jobs are not scheduled in tests`() {
        val tasks = scheduledTaskHolder.scheduledTasks.map { it.toString() }
        assertTrue(tasks.any { "BracketSyncScheduler" in it })
        assertTrue(tasks.none { "NaverEventSyncScheduler" in it }, tasks.toString())
    }

    // System properties outrank OS env vars, so beating one proves the dummy also beats an env var.
    @Test
    fun `test dummy values outrank external settings`() {
        val previous = System.setProperty("lol-api.key", "from-outside")
        try {
            assertEquals("test-key", environment.getProperty("lol-api.key"))
        } finally {
            if (previous == null) System.clearProperty("lol-api.key") else System.setProperty("lol-api.key", previous)
        }
    }
}
