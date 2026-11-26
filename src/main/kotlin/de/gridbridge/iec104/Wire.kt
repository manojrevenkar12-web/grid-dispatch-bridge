package de.gridbridge.iec104

/**
 * An in-memory TCP connection between a controlling and a controlled station, for tests and the
 * lab. Frames are encoded to bytes, delayed by [latencyMillis], and reassembled by a [FrameReader]
 * on the far side, so the full codec is in the path. [cut] simulates a broken connection: bytes
 * in flight and bytes sent while cut are lost, as they would be when a route or a modem fails.
 */
class Wire(private val latencyMillis: Long = 20) {
    private data class Packet(val at: Long, val bytes: ByteArray)

    private val toControlled = ArrayDeque<Packet>()
    private val toControlling = ArrayDeque<Packet>()
    private val controlledReader = FrameReader()
    private val controllingReader = FrameReader()

    var cut = false
        set(value) {
            if (value) {
                toControlled.clear()
                toControlling.clear()
            }
            field = value
        }

    var bytesCarried = 0L
        private set

    fun send(from: Role, frame: Frame, now: Long) {
        if (cut) return
        val bytes = ApciCodec.encode(frame)
        bytesCarried += bytes.size
        (if (from == Role.CONTROLLING) toControlled else toControlling).addLast(Packet(now + latencyMillis, bytes))
    }

    /** Frames that have arrived at [to] by [now]. */
    fun deliver(to: Role, now: Long): List<Frame> {
        val queue = if (to == Role.CONTROLLED) toControlled else toControlling
        val reader = if (to == Role.CONTROLLED) controlledReader else controllingReader
        val out = mutableListOf<Frame>()
        while (queue.isNotEmpty() && queue.first().at <= now) out += reader.feed(queue.removeFirst().bytes)
        return out
    }
}
