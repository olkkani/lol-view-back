package io.olkkani.lolviewback

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment

@SpringBootTest
@ContextTest
class LolViewBackApplicationTests {

    @Autowired
    lateinit var environment: Environment

    @Test
    fun contextLoads() {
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
