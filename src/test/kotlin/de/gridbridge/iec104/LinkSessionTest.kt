package de.gridbridge.iec104

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LinkSessionTest {
    private val asdu = byteArrayOf(100, 1, 6, 0, 1, 0, 0, 0, 0, 20)

    private fun sent(actions: List<LinkAction>) = actions.filterIsInstance<LinkAction.Send>().map { it.frame }

    private fun startedPair(params: LinkParams = LinkParams()): Pair<LinkSession, LinkSession> {
        val master = LinkSession(Role.CONTROLLING, params)
        val slave = LinkSession(Role.CONTROLLED, params)
        val act = sent(master.start(0)).single()
        val con = sent(slave.receive(act, 0)).single()
        master.receive(con, 0)
        assertEquals(LinkState.STARTED, master.state)
        assertEquals(LinkState.STARTED, slave.state)
        return master to slave
    }

    @Test
    fun `data is held until STARTDT is confirmed`() {
        val master = LinkSession(Role.CONTROLLING)
        assertTrue(sent(master.send(asdu, 0)).isEmpty())
        master.start(0)
        assertEquals(1, master.queued)
        val out = sent(master.receive(Frame.U(UFunction.STARTDT_CON), 5))
        assertEquals(listOf<Frame>(Frame.I(0, 0, asdu)), out)
    }

    @Test
    fun `no more than k I-frames are in flight`() {
        val (master, _) = startedPair(LinkParams(k = 3, w = 2))
        val out = (1..5).flatMap { sent(master.send(asdu, 10)) }
        assertEquals(3, out.size)
        assertEquals(2, master.queued)
        val released = sent(master.receive(Frame.S(2), 20))
        assertEquals(2, released.size)
        assertEquals(listOf(3, 4), released.map { (it as Frame.I).sendSeq })
    }

    @Test
    fun `receiver acknowledges after w frames, or after t2`() {
        val (_, slave) = startedPair(LinkParams(w = 3))
        assertTrue(sent(slave.receive(Frame.I(0, 0, asdu), 0)).isEmpty())
        assertTrue(sent(slave.receive(Frame.I(1, 0, asdu), 0)).isEmpty())
        assertEquals(listOf<Frame>(Frame.S(3)), sent(slave.receive(Frame.I(2, 0, asdu), 0)))
        slave.receive(Frame.I(3, 0, asdu), 1_000)
        assertTrue(sent(slave.tick(10_999)).isEmpty())
        assertEquals(listOf<Frame>(Frame.S(4)), sent(slave.tick(11_000)))
    }

    @Test
    fun `out-of-order sequence number closes the connection`() {
        val (_, slave) = startedPair()
        val actions = slave.receive(Frame.I(1, 0, asdu), 0)
        assertEquals(LinkState.CLOSED, slave.state)
        assertTrue((actions.last() as LinkAction.Close).reason.startsWith("sequence error"))
    }

    @Test
    fun `acknowledging a frame never sent closes the connection`() {
        val (master, _) = startedPair()
        master.send(asdu, 0)
        master.receive(Frame.S(5), 1)
        assertEquals(LinkState.CLOSED, master.state)
    }

    @Test
    fun `t1 closes when an I-frame is not acknowledged`() {
        val (master, _) = startedPair()
        master.send(asdu, 1_000)
        master.receive(Frame.U(UFunction.TESTFR_ACT), 15_000) // traffic, but no ack
        assertEquals(LinkState.STARTED, master.state)
        val actions = master.tick(16_000)
        assertEquals(LinkState.CLOSED, master.state)
        assertTrue((actions.last() as LinkAction.Close).reason.startsWith("t1 expired"))
    }

    @Test
    fun `idle link sends TESTFR after t3 and closes if it is never confirmed`() {
        val (master, _) = startedPair()
        assertEquals(listOf<Frame>(Frame.U(UFunction.TESTFR_ACT)), sent(master.tick(20_000)))
        assertTrue(sent(master.tick(25_000)).isEmpty())
        master.tick(35_000)
        assertEquals(LinkState.CLOSED, master.state)
    }

    @Test
    fun `TESTFR confirmation keeps an idle link alive`() {
        val (master, slave) = startedPair()
        val test = sent(master.tick(20_000)).single()
        val con = sent(slave.receive(test, 20_010)).single()
        master.receive(con, 20_020)
        master.tick(40_000)
        assertEquals(LinkState.STARTED, master.state)
    }

    @Test
    fun `sequence numbers wrap at 32768`() {
        val (master, slave) = startedPair(LinkParams(k = 12, w = 8))
        var now = 0L
        repeat(32_770) {
            for (f in sent(master.send(asdu, now))) for (r in sent(slave.receive(f, now))) master.receive(r, now)
            now += 1
            for (r in sent(slave.tick(now))) master.receive(r, now)
        }
        assertEquals(LinkState.STARTED, master.state)
        assertEquals(2, master.sendSeq)
        assertEquals(2, slave.recvSeq)
    }

    @Test
    fun `STOPDT waits for outstanding acknowledgements`() {
        val (master, slave) = startedPair()
        val i = sent(slave.send(asdu, 0)).single()
        val stop = sent(master.stop(1)).last()
        val reply = slave.receive(stop, 2)
        assertEquals(LinkState.STOPPING, slave.state)
        assertTrue(sent(reply).isEmpty())
        master.receive(i, 3)
        val ack = sent(master.tick(10_003)).first { it is Frame.S }
        assertEquals(listOf<Frame>(Frame.U(UFunction.STOPDT_CON)), sent(slave.receive(ack, 10_004)))
        assertEquals(LinkState.STOPPED, slave.state)
    }
}
