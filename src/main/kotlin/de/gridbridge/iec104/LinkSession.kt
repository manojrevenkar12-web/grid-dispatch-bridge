package de.gridbridge.iec104

/**
 * IEC 60870-5-104 link parameters. Defaults are the values from the standard (and the usual
 * utility profile): k=12 unacknowledged I-frames in flight, acknowledge after w=8 received,
 * t0 connect, t1 send/test timeout, t2 acknowledge timeout (t2 < t1), t3 idle test interval.
 */
data class LinkParams(
    val k: Int = 12,
    val w: Int = 8,
    val t0Millis: Long = 30_000,
    val t1Millis: Long = 15_000,
    val t2Millis: Long = 10_000,
    val t3Millis: Long = 20_000,
) {
    init {
        require(k in 1..32767) { "k out of range" }
        require(w in 1..k) { "w must be between 1 and k" }
        require(t2Millis < t1Millis) { "t2 must be shorter than t1" }
    }
}

enum class Role { CONTROLLING, CONTROLLED }

enum class LinkState { STOPPED, STARTING, STARTED, STOPPING, CLOSED }

sealed interface LinkAction {
    data class Send(val frame: Frame) : LinkAction

    data class Deliver(val asdu: ByteArray) : LinkAction

    data class StateChanged(val state: LinkState) : LinkAction

    data class Close(val reason: String) : LinkAction
}

/**
 * The 104 link layer as a pure state machine: no sockets, no threads, no wall clock. Every call
 * takes the current time in milliseconds and returns the actions to perform, which makes the
 * timer behaviour (t1/t2/t3), window (k/w) and sequence checks testable to the millisecond and
 * lets the lab run months of traffic in seconds. The TCP transport only feeds bytes in and
 * writes frames out.
 */
class LinkSession(val role: Role, val params: LinkParams = LinkParams(), now: Long = 0) {
    var state: LinkState = LinkState.STOPPED
        private set

    /** V(S): next send sequence number. */
    var sendSeq = 0
        private set

    /** V(R): next expected receive sequence number. */
    var recvSeq = 0
        private set

    private var peerAck = 0
    private val inFlight = ArrayDeque<Pair<Int, Long>>()
    private val outbox = ArrayDeque<ByteArray>()
    private var unackedReceived = 0
    private var firstUnackedAt = -1L
    private var lastReceivedAt = now
    private var pendingU: UFunction? = null
    private var pendingUSince = -1L

    val queued: Int get() = outbox.size
    val unacknowledged: Int get() = inFlight.size

    /** Controlling station: request data transfer (STARTDT act). */
    fun start(now: Long): List<LinkAction> {
        check(role == Role.CONTROLLING) { "only the controlling station sends STARTDT" }
        if (state != LinkState.STOPPED) return emptyList()
        return buildList {
            add(sendU(UFunction.STARTDT_ACT, now))
            addAll(transition(LinkState.STARTING))
        }
    }

    fun stop(now: Long): List<LinkAction> {
        check(role == Role.CONTROLLING) { "only the controlling station sends STOPDT" }
        if (state != LinkState.STARTED) return emptyList()
        return buildList {
            if (unackedReceived > 0) add(sendS(now))
            add(sendU(UFunction.STOPDT_ACT, now))
            addAll(transition(LinkState.STOPPING))
        }
    }

    /** Queue an ASDU for transmission; it goes out when the link is started and the k-window has room. */
    fun send(asdu: ByteArray, now: Long): List<LinkAction> {
        if (state == LinkState.CLOSED) return emptyList()
        outbox.addLast(asdu)
        return flush(now)
    }

    fun receive(frame: Frame, now: Long): List<LinkAction> {
        if (state == LinkState.CLOSED) return emptyList()
        lastReceivedAt = now
        val out = mutableListOf<LinkAction>()
        when (frame) {
            is Frame.I -> {
                if (state != LinkState.STARTED && state != LinkState.STOPPING) {
                    return close("I-frame received while data transfer is $state")
                }
                if (frame.sendSeq != recvSeq) {
                    return close("sequence error: N(S)=${frame.sendSeq}, expected $recvSeq")
                }
                recvSeq = (recvSeq + 1) % SEQ_MODULO
                if (unackedReceived == 0) firstUnackedAt = now
                unackedReceived++
                val ackError = acknowledge(frame.recvSeq)
                if (ackError != null) return close(ackError)
                out += LinkAction.Deliver(frame.asdu)
                if (unackedReceived >= params.w) out += sendS(now)
                out += flush(now)
            }
            is Frame.S -> {
                val ackError = acknowledge(frame.recvSeq)
                if (ackError != null) return close(ackError)
                if (state == LinkState.STOPPING && role == Role.CONTROLLED && inFlight.isEmpty()) {
                    out += sendU(UFunction.STOPDT_CON, now)
                    out += transition(LinkState.STOPPED)
                }
                out += flush(now)
            }
            is Frame.U -> out += onU(frame.function, now)
        }
        return out
    }

    /** Advance timers. Call at least every few hundred milliseconds. */
    fun tick(now: Long): List<LinkAction> {
        if (state == LinkState.CLOSED) return emptyList()
        inFlight.firstOrNull()?.let { (seq, sentAt) ->
            if (now - sentAt >= params.t1Millis) return close("t1 expired: I-frame $seq not acknowledged")
        }
        if (pendingU != null && now - pendingUSince >= params.t1Millis) {
            return close("t1 expired: no confirmation for $pendingU")
        }
        val out = mutableListOf<LinkAction>()
        if (unackedReceived > 0 && now - firstUnackedAt >= params.t2Millis) out += sendS(now)
        if (pendingU == null && now - lastReceivedAt >= params.t3Millis) out += sendU(UFunction.TESTFR_ACT, now)
        return out
    }

    private fun onU(function: UFunction, now: Long): List<LinkAction> =
        when (function) {
            UFunction.TESTFR_ACT -> listOf(LinkAction.Send(Frame.U(UFunction.TESTFR_CON)))
            UFunction.TESTFR_CON -> {
                if (pendingU == UFunction.TESTFR_ACT) clearPendingU()
                emptyList()
            }
            UFunction.STARTDT_ACT -> {
                if (role != Role.CONTROLLED) close("STARTDT act received by the controlling station")
                else buildList {
                    add(LinkAction.Send(Frame.U(UFunction.STARTDT_CON)))
                    addAll(transition(LinkState.STARTED))
                    addAll(flush(now))
                }
            }
            UFunction.STARTDT_CON -> {
                if (pendingU != UFunction.STARTDT_ACT) close("unexpected STARTDT con")
                else {
                    clearPendingU()
                    transition(LinkState.STARTED) + flush(now)
                }
            }
            UFunction.STOPDT_ACT -> {
                if (role != Role.CONTROLLED) close("STOPDT act received by the controlling station")
                else buildList {
                    if (unackedReceived > 0) add(sendS(now))
                    if (inFlight.isEmpty()) {
                        add(LinkAction.Send(Frame.U(UFunction.STOPDT_CON)))
                        addAll(transition(LinkState.STOPPED))
                    } else {
                        addAll(transition(LinkState.STOPPING))
                    }
                }
            }
            UFunction.STOPDT_CON -> {
                if (pendingU != UFunction.STOPDT_ACT) close("unexpected STOPDT con")
                else {
                    clearPendingU()
                    transition(LinkState.STOPPED)
                }
            }
        }

    /** Peer acknowledged everything before nr. Returns an error text when nr is outside the window. */
    private fun acknowledge(nr: Int): String? {
        val outstanding = (sendSeq - peerAck + SEQ_MODULO) % SEQ_MODULO
        val advance = (nr - peerAck + SEQ_MODULO) % SEQ_MODULO
        if (advance > outstanding) return "acknowledge error: N(R)=$nr outside [$peerAck, $sendSeq]"
        repeat(advance) { inFlight.removeFirstOrNull() }
        peerAck = nr
        return null
    }

    private fun flush(now: Long): List<LinkAction> {
        if (state != LinkState.STARTED) return emptyList()
        val out = mutableListOf<LinkAction>()
        while (outbox.isNotEmpty() && inFlight.size < params.k) {
            val asdu = outbox.removeFirst()
            out += LinkAction.Send(Frame.I(sendSeq, recvSeq, asdu))
            inFlight.addLast(sendSeq to now)
            sendSeq = (sendSeq + 1) % SEQ_MODULO
            unackedReceived = 0
            firstUnackedAt = -1
        }
        return out
    }

    private fun sendS(now: Long): LinkAction {
        unackedReceived = 0
        firstUnackedAt = -1
        return LinkAction.Send(Frame.S(recvSeq))
    }

    private fun sendU(function: UFunction, now: Long): LinkAction {
        pendingU = function
        pendingUSince = now
        return LinkAction.Send(Frame.U(function))
    }

    private fun clearPendingU() {
        pendingU = null
        pendingUSince = -1
    }

    private fun transition(next: LinkState): List<LinkAction> {
        if (state == next) return emptyList()
        state = next
        return listOf(LinkAction.StateChanged(next))
    }

    private fun close(reason: String): List<LinkAction> {
        state = LinkState.CLOSED
        outbox.clear()
        inFlight.clear()
        return listOf(LinkAction.StateChanged(LinkState.CLOSED), LinkAction.Close(reason))
    }
}
