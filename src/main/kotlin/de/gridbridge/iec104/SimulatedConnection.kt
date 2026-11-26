package de.gridbridge.iec104

/**
 * One controlling/controlled pair joined by a [Wire]: both link state machines, the control-centre
 * application on one side and an [Outstation] on the other. [step] moves time forward; it delivers
 * frames, runs the timers, and reconnects (new TCP connection, STARTDT, general interrogation)
 * [reconnectDelayMillis] after the link closes and the wire is whole again.
 */
class SimulatedConnection(
    val commonAddress: Int,
    table: PointTable,
    private val params: LinkParams = LinkParams(),
    latencyMillis: Long = 20,
    useSelectBeforeOperate: Boolean = true,
    confirmTimeoutMillis: Long = 10_000,
    private val reconnectDelayMillis: Long = 30_000,
) {
    val wire = Wire(latencyMillis)
    val centre = ControlCentre(useSelectBeforeOperate, confirmTimeoutMillis)
    val outstation = Outstation(commonAddress, table, requireSelect = useSelectBeforeOperate)

    private var master = LinkSession(Role.CONTROLLING, params)
    private var slave = LinkSession(Role.CONTROLLED, params)
    private var downSince: Long? = null
    private var started = false

    var closures = 0
        private set
    var lastCloseReason: String? = null
        private set

    /** Either side closing ends the TCP connection for both. */
    val up: Boolean get() = downSince == null && master.state == LinkState.STARTED

    fun connect(now: Long) {
        master = LinkSession(Role.CONTROLLING, params, now)
        slave = LinkSession(Role.CONTROLLED, params, now)
        started = true
        downSince = null
        run(Role.CONTROLLING, master.start(now), now)
        run(Role.CONTROLLING, master.send(AsduCodec.encode(centre.interrogation(commonAddress)), now), now)
    }

    /** Returns the command id, or null when the link is down (the caller decides the fallback). */
    fun setpoint(ioa: Int, value: Float, now: Long): Long? {
        if (!up) return null
        val (id, asdu) = centre.setpoint(commonAddress, ioa, value, now)
        run(Role.CONTROLLING, master.send(AsduCodec.encode(asdu), now), now)
        return id
    }

    fun interrogate(now: Long) {
        if (up) run(Role.CONTROLLING, master.send(AsduCodec.encode(centre.interrogation(commonAddress)), now), now)
    }

    fun reportSpontaneous(points: List<InfoObject>, now: Long) {
        if (slave.state != LinkState.STARTED || points.isEmpty()) return
        for (asdu in outstation.spontaneous(points)) run(Role.CONTROLLED, slave.send(AsduCodec.encode(asdu), now), now)
    }

    fun step(now: Long) {
        if (!started) return
        val reconnectAt = downSince?.plus(reconnectDelayMillis)
        if (reconnectAt != null) {
            if (now >= reconnectAt && !wire.cut) connect(now)
            return
        }
        for (frame in wire.deliver(Role.CONTROLLED, now)) run(Role.CONTROLLED, slave.receive(frame, now), now)
        for (frame in wire.deliver(Role.CONTROLLING, now)) run(Role.CONTROLLING, master.receive(frame, now), now)
        run(Role.CONTROLLED, slave.tick(now), now)
        run(Role.CONTROLLING, master.tick(now), now)
        centre.tick(now)
    }

    private fun run(side: Role, actions: List<LinkAction>, now: Long) {
        for (action in actions) {
            when (action) {
                is LinkAction.Send -> wire.send(side, action.frame, now)
                is LinkAction.Deliver -> deliver(side, action.asdu, now)
                is LinkAction.StateChanged -> Unit
                is LinkAction.Close -> closed(action.reason, now)
            }
        }
    }

    private fun deliver(side: Role, bytes: ByteArray, now: Long) {
        if (side == Role.CONTROLLED) {
            val replies =
                try {
                    outstation.handle(AsduCodec.decode(bytes), now)
                } catch (e: UnknownTypeException) {
                    emptyList()
                }
            for (reply in replies) run(Role.CONTROLLED, slave.send(AsduCodec.encode(reply), now), now)
        } else {
            for (next in centre.receive(AsduCodec.decode(bytes), now)) run(Role.CONTROLLING, master.send(AsduCodec.encode(next), now), now)
        }
    }

    private fun closed(reason: String, now: Long) {
        if (downSince != null) return
        closures++
        lastCloseReason = reason
        downSince = now
        centre.linkLost(now)
    }
}
