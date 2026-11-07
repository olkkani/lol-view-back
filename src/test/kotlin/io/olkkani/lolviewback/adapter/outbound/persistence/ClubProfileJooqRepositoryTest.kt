package io.olkkani.lolviewback.adapter.outbound.persistence

import io.olkkani.lolviewback.adapter.outbound.persistence.dao.ClubProfileRepository
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.Club
import io.olkkani.lolviewback.adapter.outbound.persistence.entity.ClubProfile
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.time.LocalDate

@Testcontainers
@SpringBootTest
class ClubProfileJooqRepositoryTest {

    companion object {
        @Container
        @ServiceConnection
        val postgres = PostgreSQLContainer("postgres:16-alpine")
    }

    @Autowired
    lateinit var clubRepository: ClubRepository

    @Autowired
    lateinit var clubProfileRepository: ClubProfileRepository

    @Autowired
    lateinit var clubProfileJooqRepository: ClubProfileJooqRepository

    @Test
    fun `findAllActive excludes the seeded TBD profile that has no club`() {
        val club = clubRepository.save(Club(isActive = true))
        clubProfileRepository.save(
            ClubProfile(
                clubName = "Test Club",
                abbreviation = "TST",
                logoUrl = "https://example.com/tst.png",
                effectiveFrom = LocalDate.now().minusYears(1),
                club = club,
            ),
        )

        val abbreviations = clubProfileJooqRepository.findAllActive(userId = 1L).map { it.abbreviation }

        assertTrue("TST" in abbreviations)
        assertFalse("TBD" in abbreviations)
    }
}
