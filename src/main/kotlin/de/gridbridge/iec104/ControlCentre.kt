package de.gridbridge.iec104

/**
 * The last value seen for a point: when the frame arrived ([receivedAt]), why (COT), and, for
 * time-tagged types, when the outstation acquired it ([sourceTime], epoch millis). A value can
 * arrive fresh but carry an old time tag; that is how a frozen acquisition shows up.
 */
data class PointValue(val value: Double, val quality: Quality, val receivedAt: Long, val cause: Int, val sourceTime: Long? = null) {
    fun sourceAge(now: Long): Long = now - (sourceTime ?: receivedAt)
}

enum class CommandPhase { SELECTING, EXECUTING, CONFIRMED, TERMINATED, REJECTED, TIMED_OUT }

data class CommandStatus(
    val id: Long,
    val commonAddress: Int,
    val ioa: Int,
    val value: Float,
    val phase: CommandPhase,
    val issuedAt: Long,
    val updatedAt: Long,
    val reason: String? = null,
) {
    val open: Boolean get() = phase == CommandPhase.SELECTING || phase == CommandPhase.EXECUTING
}

/**
 * The controlling-station application layer for one connection: keeps the latest value of every
 * monitored point and drives set-point commands through select, execute, confirmation and
 * termination. A command that is not confirmed within [confirmTimeoutMillis] is marked TIMED_OUT
 * so the dispatcher can fall back; it is never retried blindly.
 */
class ControlCentre(
    private val useSelectBeforeOperate: Boolean = true,
    private val confirmTimeoutMillis: Long = 10_000,
) {
    private val points = HashMap<Pair<Int, Int>, PointValue>()
    private val commands = LinkedHashMap<Long, CommandStatus>()
    private val open = LinkedHashMap<Long, CommandStatus>()
    private val openByPoint = HashMap<Pair<Int, Int>, Long>()
    private var nextId = 1L
    private val listeners = mutableListOf<(CommandStatus) -> Unit>()

    fun onCommandUpdate(listener: (CommandStatus) -> Unit) {
        listeners += listener
    }

    fun point(commonAddress: Int, ioa: Int): PointValue? = points[commonAddress to ioa]

    fun command(id: Long): CommandStatus? = commands[id]

    fun openCommands(): List<CommandStatus> = open.values.toList()

    fun interrogation(commonAddress: Int): Asdu = Asdu(TypeId.C_IC_NA_1, Cot.ACTIVATION, commonAddress, listOf(InfoObject.Interrogation()))

    /** Start a set-point command. Returns the command id and the first ASDU to send. A second command for the same point supersedes the first. */
    fun setpoint(commonAddress: Int, ioa: Int, value: Float, now: Long): Pair<Long, Asdu> {
        val key = commonAddress to ioa
        openByPoint[key]?.let { prev -> if (commands.getValue(prev).open) update(prev, CommandPhase.REJECTED, now, "superseded") }
        val id = nextId++
        val phase = if (useSelectBeforeOperate) CommandPhase.SELECTING else CommandPhase.EXECUTING
        commands[id] = CommandStatus(id, commonAddress, ioa, value, phase, now, now).also { open[id] = it }
        openByPoint[key] = id
        trim()
        return id to Asdu(TypeId.C_SE_NC_1, Cot.ACTIVATION, commonAddress, listOf(InfoObject.SetpointFloat(ioa, value, select = useSelectBeforeOperate)))
    }

    /** Handle an ASDU from the outstation. Returns ASDUs to send back (the execute step after a confirmed select). */
    fun receive(asdu: Asdu, now: Long): List<Asdu> {
        if (!asdu.type.isCommand) {
            for (obj in asdu.objects) {
                when (obj) {
                    is InfoObject.ShortFloat -> points[asdu.commonAddress to obj.ioa] = PointValue(obj.value.toDouble(), obj.quality, now, asdu.cause, obj.time?.toEpochMilli())
                    is InfoObject.SinglePoint -> points[asdu.commonAddress to obj.ioa] = PointValue(if (obj.on) 1.0 else 0.0, obj.quality, now, asdu.cause, obj.time?.toEpochMilli())
                    else -> Unit
                }
            }
            return emptyList()
        }
        if (asdu.type != TypeId.C_SE_NC_1) return emptyList()
        val obj = asdu.objects.single() as InfoObject.SetpointFloat
        val id = openByPoint[asdu.commonAddress to obj.ioa] ?: return emptyList()
        val cmd = commands.getValue(id)
        if (asdu.negative) {
            update(id, CommandPhase.REJECTED, now, "negative confirmation, COT ${asdu.cause}")
            return emptyList()
        }
        return when {
            asdu.cause == Cot.ACTIVATION_CON && obj.select && cmd.phase == CommandPhase.SELECTING -> {
                update(id, CommandPhase.EXECUTING, now)
                listOf(Asdu(TypeId.C_SE_NC_1, Cot.ACTIVATION, asdu.commonAddress, listOf(InfoObject.SetpointFloat(obj.ioa, cmd.value, select = false))))
            }
            asdu.cause == Cot.ACTIVATION_CON && !obj.select && cmd.phase == CommandPhase.EXECUTING -> {
                update(id, CommandPhase.CONFIRMED, now)
                emptyList()
            }
            asdu.cause == Cot.ACTIVATION_TERM -> {
                update(id, CommandPhase.TERMINATED, now)
                emptyList()
            }
            else -> emptyList()
        }
    }

    /** Expire commands that were not confirmed in time. */
    fun tick(now: Long): List<CommandStatus> {
        if (open.isEmpty()) return emptyList()
        return open.values.filter { now - it.issuedAt >= confirmTimeoutMillis }.map {
            update(it.id, CommandPhase.TIMED_OUT, now, "no confirmation within ${confirmTimeoutMillis / 1000} s")
        }
    }

    /** The link dropped: every open command is lost. */
    fun linkLost(now: Long): List<CommandStatus> = openCommands().map { update(it.id, CommandPhase.TIMED_OUT, now, "link lost") }

    private fun update(id: Long, phase: CommandPhase, now: Long, reason: String? = null): CommandStatus {
        val next = commands.getValue(id).copy(phase = phase, updatedAt = now, reason = reason)
        commands[id] = next
        if (next.open) open[id] = next else open.remove(id)
        // A confirmed command stays addressable for the ACT_TERM that follows it.
        if (!next.open && phase != CommandPhase.CONFIRMED) openByPoint.remove(next.commonAddress to next.ioa, id)
        listeners.forEach { it(next) }
        return next
    }

    private fun trim() {
        if (commands.size <= 4_000) return
        val it = commands.entries.iterator()
        while (commands.size > 2_000 && it.hasNext()) {
            val e = it.next()
            if (!e.value.open && openByPoint[e.value.commonAddress to e.value.ioa] != e.key) it.remove()
        }
    }
}
