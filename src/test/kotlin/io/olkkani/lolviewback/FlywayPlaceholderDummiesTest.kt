package io.olkkani.lolviewback

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.io.DefaultResourceLoader

/** Guards the wiring of config/application.yaml: it must beat the `common` document's env-backed values. */
class FlywayPlaceholderDummiesTest {

    @Test
    fun `test dummies outrank the common profile's env backed placeholders`() {
        val environment = StandardEnvironment()
        ConfigDataEnvironmentPostProcessor.applyTo(environment, DefaultResourceLoader(), null, "common")

        listOf("lolApiUrlTournament", "lolApiUrlMatch", "lolApiUrlSets", "pandascoreApiUrlBrackets").forEach {
            val value = environment.getProperty("spring.flyway.placeholders.$it")
            // boolean assert: a wiring mistake must not print a real URL
            assertTrue(value?.startsWith("http://dummy.test/") == true, it)
        }
    }
}
