package de.gridbridge.app.gateway

import de.gridbridge.app.config.GridBridgeProperties
import de.gridbridge.dispatch.Ioa
import de.gridbridge.dispatch.PlantSpec
import de.gridbridge.dispatch.PlantView
import de.gridbridge.dispatch.Portfolio
import de.gridbridge.iec104.CommandStatus
import de.gridbridge.iec104.ControlCentre
import de.gridbridge.iec104.Iec104Client
import de.gridbridge.iec104.LinkState
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.DisposableBean
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap

/** Where each plant's RTU listens. Configuration in deployment; the sim profile provides its own. */
fun interface RtuDirectory {
    fun endpoint(plantId: String): Pair<String, Int>?
}

@Component
class ConfiguredRtuDirectory(private val props: GridBridgeProperties) : RtuDirectory {
    override fun endpoint(plantId: String): Pair<String, Int>? =
        props.rtus[plantId]?.let { val (h, p) = it.split(":"); h to p.toInt() }
}

/**
 * One IEC 104 connection per plant. A lost connection is re-opened on the next dispatch tick
 * (the TCP connect is bounded by t0); while it is down the plant counts as LINK_DOWN.
 */
@Component
class PlantGateway(private val directories: List<RtuDirectory>) : DisposableBean {
    private val log = LoggerFactory.getLogger(javaClass)
    private val clients = ConcurrentHashMap<String, Iec104Client>()
    private val listeners = mutableListOf<(PlantSpec, CommandStatus) -> Unit>()
    val specs: List<PlantSpec> = Portfolio.default

    fun onCommandUpdate(listener: (PlantSpec, CommandStatus) -> Unit) {
        listeners += listener
    }

    /** The sim profile's directory wins over configuration. */
    private fun endpoint(id: String) = directories.sortedBy { if (it is ConfiguredRtuDirectory) 1 else 0 }.firstNotNullOfOrNull { it.endpoint(id) }

    fun reconnect() {
        for (spec in specs) {
            val existing = clients[spec.id]
            if (existing != null && existing.closeReason == null) continue
            if (existing != null) log.warn("{}: link closed ({}), reconnecting", spec.id, existing.closeReason)
            val (host, port) = endpoint(spec.id) ?: continue
            try {
                val centre = ControlCentre()
                centre.onCommandUpdate { st -> listeners.forEach { it(spec, st) } }
                clients[spec.id] = Iec104Client(host, port, spec.commonAddress, centre)
            } catch (e: Exception) {
                clients.remove(spec.id)
                log.warn("{}: connect to {}:{} failed: {}", spec.id, host, port, e.message)
            }
        }
    }

    fun linkUp(id: String): Boolean = clients[id]?.let { it.closeReason == null && it.state == LinkState.STARTED } ?: false

    fun view(spec: PlantSpec): PlantView {
        val client = clients[spec.id]
        val up = linkUp(spec.id)
        if (client == null) return PlantView(spec, false, null, null, null, null)
        val c = client.centre
        return synchronized(c) {
            val ca = spec.commonAddress
            PlantView(spec, up, c.point(ca, Ioa.ACTIVE_POWER), c.point(ca, Ioa.STATE_OF_CHARGE), c.point(ca, Ioa.AVAILABLE_POWER), c.point(ca, Ioa.READY))
        }
    }

    /** Sends a set-point; null when the link is down. */
    fun setpoint(id: String, mw: Double): Long? {
        if (!linkUp(id)) return null
        return clients.getValue(id).setpoint(Ioa.SETPOINT, mw.toFloat())
    }

    fun interrogateAll() = clients.values.filter { it.closeReason == null }.forEach { it.interrogate() }

    fun tickCommands(now: Long) = clients.values.forEach { synchronized(it.centre) { it.centre.tick(now) } }

    override fun destroy() = clients.values.forEach { it.close() }
}
