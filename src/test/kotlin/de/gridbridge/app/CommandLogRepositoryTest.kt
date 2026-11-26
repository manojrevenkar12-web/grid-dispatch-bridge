package de.gridbridge.app

import de.gridbridge.app.commands.CommandLogEntry
import de.gridbridge.app.commands.CommandLogRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.data.domain.PageRequest
import org.springframework.test.context.ActiveProfiles
import java.time.Instant

/** Runs the Flyway migration on H2 (PostgreSQL mode) and checks the queries the service uses. */
@DataJpaTest
@ActiveProfiles("test")
class CommandLogRepositoryTest(@Autowired private val repo: CommandLogRepository) {
    @Test
    fun `latest entry per plant and command, newest first`() {
        val t = Instant.parse("2026-11-26T12:00:00Z")
        repo.save(CommandLogEntry("bess-hh-01", 1, 20.0, 20.0, "redispatch", "dispatcher", "SELECTING", null, t, t))
        repo.save(CommandLogEntry("hydro-01", 1, 30.0, 28.0, "redispatch (ramp)", "dispatcher", "SELECTING", null, t, t))
        val e = repo.findFirstByPlantIdAndLinkCommandIdOrderByIdDesc("hydro-01", 1)!!
        e.phase = "TERMINATED"
        repo.save(e)
        assertEquals(28.0, repo.findFirstByPlantIdAndLinkCommandIdOrderByIdDesc("hydro-01", 1)!!.sentMw)
        assertEquals(listOf("hydro-01", "bess-hh-01"), repo.findAllByOrderByIdDesc(PageRequest.of(0, 10)).map { it.plantId })
        assertEquals(1, repo.countByPhase("TERMINATED"))
    }
}
