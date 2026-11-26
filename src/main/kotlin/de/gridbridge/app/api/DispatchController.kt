package de.gridbridge.app.api

import de.gridbridge.app.commands.CommandLogEntry
import de.gridbridge.app.commands.CommandLogRepository
import de.gridbridge.app.gateway.DeviationStore
import de.gridbridge.app.gateway.DispatchService
import de.gridbridge.app.gateway.ManualResult
import de.gridbridge.app.schedule.InvalidScheduleException
import de.gridbridge.app.schedule.ScheduleMessage
import de.gridbridge.app.schedule.ScheduleStore
import org.springframework.data.domain.PageRequest
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.security.Principal
import java.time.Instant

data class PlantDto(
    val id: String,
    val kind: String,
    val linkUp: Boolean,
    val health: String,
    val powerMw: Double?,
    val socPct: Double?,
    val availableMw: Double?,
    val ready: Boolean?,
    val sourceAgeSeconds: Long?,
)

data class SetpointRequest(val mw: Double)

data class SetpointResponse(val status: String, val commandId: Long?, val requestedMw: Double, val allowedMw: Double?, val rules: List<String>)

data class ExplanationDto(val deviationId: Long, val text: String, val source: String)

@RestController
@RequestMapping("/api")
class DispatchController(
    private val dispatch: DispatchService,
    private val schedules: ScheduleStore,
    private val commands: CommandLogRepository,
    private val deviations: DeviationStore,
) {
    @GetMapping("/plants")
    fun plants(): List<PlantDto> {
        val now = System.currentTimeMillis()
        return dispatch.status().map { s ->
            val v = s.view
            PlantDto(v.spec.id, v.spec.kind.name, v.linkUp, s.health.name, v.power?.value, v.soc?.value, v.available?.value, v.ready?.let { it.value > 0.5 }, v.power?.let { it.sourceAge(now) / 1000 })
        }
    }

    @GetMapping("/commands")
    fun commands(@RequestParam(defaultValue = "50") limit: Int): List<CommandLogEntry> = commands.findAllByOrderByIdDesc(PageRequest.of(0, limit.coerceIn(1, 500)))

    @GetMapping("/schedules")
    fun schedules(): List<ScheduleMessage> = schedules.upcoming(Instant.now()).map { ScheduleMessage(Instant.ofEpochMilli(it.startMillis), it.portfolioMw, it.unitMw, "store") }

    @PostMapping("/schedules")
    fun submit(@RequestBody msg: ScheduleMessage): ResponseEntity<ScheduleMessage> {
        schedules.accept(msg.copy(source = "rest"))
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(msg)
    }

    @PostMapping("/plants/{id}/setpoint")
    fun setpoint(@PathVariable id: String, @RequestBody req: SetpointRequest, principal: Principal): ResponseEntity<SetpointResponse> =
        when (val r = dispatch.manualSetpoint(id, req.mw, principal.name)) {
            is ManualResult.Sent -> ResponseEntity.status(HttpStatus.ACCEPTED).body(SetpointResponse("sent", r.commandId, req.mw, r.decision.allowedMw, r.decision.rules.map { it.name }))
            is ManualResult.Blocked -> ResponseEntity.status(HttpStatus.CONFLICT).body(SetpointResponse("blocked", null, req.mw, null, r.decision.rules.map { it.name }))
            is ManualResult.LinkDown -> ResponseEntity.status(HttpStatus.CONFLICT).body(SetpointResponse("link-down", null, req.mw, null, emptyList()))
        }

    @PostMapping("/plants/{id}/clear-frozen")
    fun clearFrozen(@PathVariable id: String): ResponseEntity<Void> {
        dispatch.clearFrozen(id)
        return ResponseEntity.noContent().build()
    }

    @GetMapping("/deviations")
    fun deviations(@RequestParam(defaultValue = "20") limit: Int) = deviations.recent(limit.coerceIn(1, 200))

    @GetMapping("/deviations/{id}/explanation")
    fun explain(@PathVariable id: Long): ResponseEntity<ExplanationDto> =
        deviations.explain(id)?.let { ResponseEntity.ok(ExplanationDto(id, it.text, it.source)) } ?: ResponseEntity.notFound().build()

    @ExceptionHandler(InvalidScheduleException::class)
    fun badSchedule(e: InvalidScheduleException) = ResponseEntity.badRequest().body(mapOf("error" to e.message))

    @ExceptionHandler(NoSuchElementException::class)
    fun unknown(e: NoSuchElementException) = ResponseEntity.status(HttpStatus.NOT_FOUND).body(mapOf("error" to "unknown plant ${e.message}"))
}
