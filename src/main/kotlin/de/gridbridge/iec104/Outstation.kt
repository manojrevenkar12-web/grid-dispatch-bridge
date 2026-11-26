package de.gridbridge.iec104

/** What the field device behind an outstation exposes. The lab and the TCP simulator both implement it. */
interface PointTable {
    /** Every monitored point, for a station interrogation. */
    fun snapshot(now: Long): List<InfoObject>

    fun isSetpoint(ioa: Int): Boolean

    fun isSwitch(ioa: Int): Boolean

    /** Apply an executed set-point. Return false when the device refuses it (local mode, tripped). */
    fun applySetpoint(ioa: Int, value: Float, now: Long): Boolean

    fun applySwitch(ioa: Int, on: Boolean, now: Long): Boolean
}

/**
 * The controlled-station application layer (an RTU or plant controller). It answers station
 * interrogation (ACT_CON, the points with COT 20, ACT_TERM), enforces select-before-operate for
 * commands (a select is held for [selectTimeoutMillis]; an execute must match it), and mirrors
 * unknown type, common address or IOA back with the negative bit as the standard asks.
 */
class Outstation(
    val commonAddress: Int,
    private val table: PointTable,
    private val selectTimeoutMillis: Long = 10_000,
    private val requireSelect: Boolean = true,
) {
    private data class Selection(val value: Float, val on: Boolean, val at: Long)

    private val selections = HashMap<Int, Selection>()

    var commandsExecuted = 0
        private set
    var commandsRefused = 0
        private set

    fun handle(asdu: Asdu, now: Long): List<Asdu> {
        if (asdu.commonAddress != commonAddress && asdu.commonAddress != 0xFFFF) {
            return listOf(mirror(asdu, Cot.UNKNOWN_CA))
        }
        if (!asdu.type.isCommand) return listOf(mirror(asdu, Cot.UNKNOWN_TYPE))
        if (asdu.cause != Cot.ACTIVATION) return listOf(mirror(asdu, Cot.UNKNOWN_COT))
        val obj = asdu.objects.single()
        return when (obj) {
            is InfoObject.Interrogation -> interrogation(asdu, now)
            is InfoObject.SetpointFloat -> command(asdu, obj.ioa, obj.select, now, table.isSetpoint(obj.ioa), Selection(obj.value, false, now)) {
                table.applySetpoint(obj.ioa, obj.value, now)
            }
            is InfoObject.SingleCommand -> command(asdu, obj.ioa, obj.select, now, table.isSwitch(obj.ioa), Selection(0f, obj.on, now)) {
                table.applySwitch(obj.ioa, obj.on, now)
            }
            else -> listOf(mirror(asdu, Cot.UNKNOWN_TYPE))
        }
    }

    /** Spontaneous report of changed points (COT 3), split to fit the APDU size. */
    fun spontaneous(points: List<InfoObject>): List<Asdu> =
        points.groupBy { typeFor(it) }.flatMap { (type, objs) ->
            objs.chunked(MAX_OBJECTS_PER_ASDU).map { Asdu(type, Cot.SPONTANEOUS, commonAddress, it) }
        }

    private fun interrogation(asdu: Asdu, now: Long): List<Asdu> =
        buildList {
            add(asdu.copy(cause = Cot.ACTIVATION_CON))
            table.snapshot(now).groupBy { typeFor(it, interrogated = true) }.forEach { (type, objs) ->
                objs.chunked(MAX_OBJECTS_PER_ASDU).forEach { add(Asdu(type, Cot.INTERROGATED, commonAddress, it)) }
            }
            add(asdu.copy(cause = Cot.ACTIVATION_TERM))
        }

    private inline fun command(asdu: Asdu, ioa: Int, select: Boolean, now: Long, known: Boolean, request: Selection, apply: () -> Boolean): List<Asdu> {
        if (!known) return listOf(mirror(asdu, Cot.UNKNOWN_IOA))
        if (select) {
            selections[ioa] = request
            return listOf(asdu.copy(cause = Cot.ACTIVATION_CON))
        }
        if (requireSelect) {
            val held = selections.remove(ioa)
            val valid = held != null && now - held.at <= selectTimeoutMillis && held.value == request.value && held.on == request.on
            if (!valid) {
                commandsRefused++
                return listOf(asdu.copy(cause = Cot.ACTIVATION_CON, negative = true))
            }
        }
        if (!apply()) {
            commandsRefused++
            return listOf(asdu.copy(cause = Cot.ACTIVATION_CON, negative = true))
        }
        commandsExecuted++
        return listOf(asdu.copy(cause = Cot.ACTIVATION_CON), asdu.copy(cause = Cot.ACTIVATION_TERM))
    }

    private fun mirror(asdu: Asdu, cause: Int): Asdu = asdu.copy(cause = cause, negative = true)

    private fun typeFor(obj: InfoObject, interrogated: Boolean = false): TypeId =
        when (obj) {
            is InfoObject.ShortFloat -> if (obj.time != null && !interrogated) TypeId.M_ME_TF_1 else TypeId.M_ME_NC_1
            is InfoObject.SinglePoint -> if (obj.time != null && !interrogated) TypeId.M_SP_TB_1 else TypeId.M_SP_NA_1
            else -> throw IllegalArgumentException("not a monitored point: $obj")
        }

    private companion object {
        const val MAX_OBJECTS_PER_ASDU = 20
    }
}
