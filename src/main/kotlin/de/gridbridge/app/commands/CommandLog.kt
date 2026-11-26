package de.gridbridge.app.commands

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant

/** Every set-point the gateway sent and what became of it. The audit trail for the desk and for settlement questions. */
@Entity
@Table(name = "command_log")
class CommandLogEntry(
    @Column(name = "plant_id", nullable = false) var plantId: String = "",
    @Column(name = "link_command_id", nullable = false) var linkCommandId: Long = 0,
    @Column(name = "requested_mw", nullable = false) var requestedMw: Double = 0.0,
    @Column(name = "sent_mw", nullable = false) var sentMw: Double = 0.0,
    @Column(nullable = false) var reason: String = "",
    @Column(nullable = false) var origin: String = "",
    @Column(nullable = false) var phase: String = "SELECTING",
    @Column(name = "phase_reason") var phaseReason: String? = null,
    @Column(name = "issued_at", nullable = false) var issuedAt: Instant = Instant.EPOCH,
    @Column(name = "updated_at", nullable = false) var updatedAt: Instant = Instant.EPOCH,
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
)

interface CommandLogRepository : JpaRepository<CommandLogEntry, Long> {
    fun findFirstByPlantIdAndLinkCommandIdOrderByIdDesc(plantId: String, linkCommandId: Long): CommandLogEntry?

    fun findAllByOrderByIdDesc(page: Pageable): List<CommandLogEntry>

    fun countByPhase(phase: String): Long
}
