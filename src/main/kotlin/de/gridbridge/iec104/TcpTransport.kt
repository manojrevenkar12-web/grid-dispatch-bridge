package de.gridbridge.iec104

import java.io.Closeable
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Runs a [LinkSession] over a real TCP socket. One virtual thread reads, one ticks the timers;
 * all session access is under a single lock, so the state machine stays single-threaded.
 * [onAsdu] gets every delivered ASDU and returns the ASDUs to send in reply.
 */
class TcpLink(
    private val socket: Socket,
    role: Role,
    params: LinkParams = LinkParams(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val onAsdu: (ByteArray) -> List<ByteArray>,
    private val onClose: (String) -> Unit = {},
) : Closeable {
    private val lock = ReentrantLock()
    private val session = LinkSession(role, params, clock())
    private val out = socket.getOutputStream()

    @Volatile
    var closeReason: String? = null
        private set

    val state: LinkState get() = lock.withLock { session.state }

    init {
        socket.tcpNoDelay = true
        Thread.ofVirtual().name("iec104-read-${socket.port}").start(::readLoop)
        Thread.ofVirtual().name("iec104-timer-${socket.port}").start(::timerLoop)
    }

    fun start() = lock.withLock { perform(session.start(clock())) }

    fun send(asdu: ByteArray) = lock.withLock { perform(session.send(asdu, clock())) }

    override fun close() = shut("closed locally")

    private fun readLoop() {
        val reader = FrameReader()
        val buf = ByteArray(1024)
        try {
            val input = socket.getInputStream()
            while (true) {
                val n = input.read(buf)
                if (n < 0) return shut("peer closed the connection")
                val frames = reader.feed(buf, n)
                lock.withLock { frames.forEach { perform(session.receive(it, clock())) } }
            }
        } catch (e: ProtocolException) {
            shut("protocol error: ${e.message}")
        } catch (e: SocketException) {
            shut("socket: ${e.message}")
        }
    }

    private fun timerLoop() {
        while (closeReason == null) {
            lock.withLock { perform(session.tick(clock())) }
            Thread.sleep(TICK_MILLIS)
        }
    }

    private fun perform(actions: List<LinkAction>) {
        for (action in actions) {
            when (action) {
                is LinkAction.Send -> out.write(ApciCodec.encode(action.frame))
                is LinkAction.Deliver -> onAsdu(action.asdu).forEach { perform(session.send(it, clock())) }
                is LinkAction.Close -> shut(action.reason)
                is LinkAction.StateChanged -> Unit
            }
        }
        out.flush()
    }

    private fun shut(reason: String) {
        if (closeReason != null) return
        closeReason = reason
        runCatching { socket.close() }
        onClose(reason)
    }

    private companion object {
        const val TICK_MILLIS = 100L
    }
}

/** An outstation listening on TCP (the RTU simulator). Port 2404 is the registered IEC 104 port. */
class Iec104Server(
    private val port: Int,
    private val outstation: Outstation,
    private val params: LinkParams = LinkParams(),
) : Closeable {
    private val server = ServerSocket()
    private val links = mutableListOf<TcpLink>()

    val boundPort: Int get() = server.localPort

    fun start(): Iec104Server {
        server.reuseAddress = true
        server.bind(InetSocketAddress("127.0.0.1", port))
        Thread.ofVirtual().name("iec104-accept").start {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                synchronized(links) {
                    links += TcpLink(socket, Role.CONTROLLED, params, onAsdu = { bytes ->
                        synchronized(outstation) {
                            outstation.handle(AsduCodec.decode(bytes), System.currentTimeMillis()).map(AsduCodec::encode)
                        }
                    })
                }
            }
        }
        return this
    }

    /** Cyclic or spontaneous report to every connection that has started data transfer. */
    fun publish(points: List<InfoObject>) {
        val asdus = synchronized(outstation) { outstation.spontaneous(points) }.map(AsduCodec::encode)
        synchronized(links) {
            links.removeAll { it.closeReason != null }
            links.filter { it.state == LinkState.STARTED }.forEach { link -> asdus.forEach(link::send) }
        }
    }

    val connections: Int get() = synchronized(links) { links.count { it.closeReason == null } }

    override fun close() {
        server.close()
        synchronized(links) { links.forEach(TcpLink::close) }
    }
}

/** The control-centre side over TCP: connects within t0, starts data transfer and interrogates. */
class Iec104Client(
    host: String,
    port: Int,
    val commonAddress: Int,
    val centre: ControlCentre = ControlCentre(),
    params: LinkParams = LinkParams(),
) : Closeable {
    private val link: TcpLink

    init {
        val socket = Socket()
        socket.connect(InetSocketAddress(host, port), params.t0Millis.toInt())
        link =
            TcpLink(socket, Role.CONTROLLING, params, onAsdu = { bytes ->
                synchronized(centre) { centre.receive(AsduCodec.decode(bytes), System.currentTimeMillis()).map(AsduCodec::encode) }
            }, onClose = { synchronized(centre) { centre.linkLost(System.currentTimeMillis()) } })
        link.start()
        link.send(AsduCodec.encode(centre.interrogation(commonAddress)))
    }

    val state: LinkState get() = link.state

    val closeReason: String? get() = link.closeReason

    fun interrogate() = link.send(AsduCodec.encode(synchronized(centre) { centre.interrogation(commonAddress) }))

    fun setpoint(ioa: Int, value: Float): Long {
        val (id, asdu) = synchronized(centre) { centre.setpoint(commonAddress, ioa, value, System.currentTimeMillis()) }
        link.send(AsduCodec.encode(asdu))
        return id
    }

    override fun close() = link.close()
}
