package io.olkkani.lolviewback.adapter.config

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** A template without its placeholder would silently send requests with no id. */
class ApiUrlTemplateTest {
    private val noPlaceholder = "http://localhost:1/path?id="

    @Test
    fun `rejects a lol url without its placeholder`() {
        assertThrows<IllegalArgumentException> {
            LolApiProperties.Url(tournament = noPlaceholder, match = noPlaceholder, sets = noPlaceholder)
        }
    }

    @Test
    fun `rejects a pandascore url without its placeholder`() {
        assertThrows<IllegalArgumentException> { PandaScoreProperties.Url(brackets = noPlaceholder) }
    }

    @Test
    fun `rejects a naver url missing one of its placeholders`() {
        assertThrows<IllegalArgumentException> {
            NaverApiProperties.Url(scheduleMonth = "http://localhost:1/month?month={month}")
        }
    }
}
