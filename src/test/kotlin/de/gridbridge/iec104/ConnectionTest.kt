package de.gridbridge.iec104

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ConnectionTest {
    private class Rtu : PointTable {
        var setpoint = 0f
        var refuse = false
        var applied = 0

        override fun snapshot(now: Long) = listOf<InfoObject>(InfoObject.ShortFloat(1001, setpoint), InfoObject.SinglePoint(2001, true))

        override fun isSetpoint(ioa: Int) = ioa == 6001

        override fun isSwitch(ioa: Int) = false

        override fun applySetpoint(ioa: Int, value: Float, now: Long): Boolean {
            if (refuse) return false
            setpoint = value
            applied++
            return true
        }

        override fun applySwitch(ioa: Int, on: Boolean, now: Long) = false
    }

    private fun run(conn: SimulatedConnection, from: Long, to: Long, stepMillis: Long = 10) {
        var t = from
        while (t <= to) {
            conn.step(t)
            t += stepMillis
        }
    }

    @Test
    fun `connect starts data transfer and loads every point by interrogation`() {
        val rtu = Rtu()
        val conn = SimulatedConnection(5, rtu)
        conn.connect(0)
        run(conn, 0, 500)
        assertTrue(conn.up)
        assertEquals(Cot.INTERROGATED, conn.centre.point(5, 1001)!!.cause)
        assertEquals(1.0, conn.centre.point(5, 2001)!!.value, 0.0)
    }

    @Test
    fun `set-point goes through select, execute, confirmation and termination`() {
        val rtu = Rtu()
        val conn = SimulatedConnection(5, rtu)
        val phases = mutableListOf<CommandPhase>()
        conn.centre.onCommandUpdate { phases += it.phase }
        conn.connect(0)
        run(conn, 0, 200)
        val id = conn.setpoint(6001, 42f, 200)!!
        run(conn, 200, 600)
        assertEquals(42f, rtu.setpoint)
        assertEquals(CommandPhase.TERMINATED, conn.centre.command(id)!!.phase)
        assertEquals(listOf(CommandPhase.EXECUTING, CommandPhase.CONFIRMED, CommandPhase.TERMINATED), phases)
    }

    @Test
    fun `refused command and unknown IOA come back negative`() {
        val rtu = Rtu().apply { refuse = true }
        val conn = SimulatedConnection(5, rtu)
        conn.connect(0)
        run(conn, 0, 200)
        val refused = conn.setpoint(6001, 10f, 200)!!
        val unknown = conn.setpoint(6999, 10f, 200)!!
        run(conn, 200, 600)
        assertEquals(CommandPhase.REJECTED, conn.centre.command(refused)!!.phase)
        assertEquals(CommandPhase.REJECTED, conn.centre.command(unknown)!!.phase)
        assertTrue(conn.centre.command(unknown)!!.reason!!.contains("COT 47"))
        assertEquals(0, rtu.applied)
    }

    @Test
    fun `an execute without a matching select is refused by the outstation`() {
        val rtu = Rtu()
        val outstation = Outstation(5, rtu)
        val execute = Asdu(TypeId.C_SE_NC_1, Cot.ACTIVATION, 5, listOf(InfoObject.SetpointFloat(6001, 7f, select = false)))
        assertTrue(outstation.handle(execute, 0).single().negative)
        outstation.handle(execute.copy(objects = listOf(InfoObject.SetpointFloat(6001, 8f, select = true))), 0)
        assertTrue(outstation.handle(execute, 100).single().negative) // value differs from the selection
        outstation.handle(execute.copy(objects = listOf(InfoObject.SetpointFloat(6001, 7f, select = true))), 1_000)
        assertTrue(outstation.handle(execute, 12_000).single().negative) // selection expired
        assertEquals(0, rtu.applied)
    }

    @Test
    fun `a cut wire drops the link, open commands time out, and the link comes back`() {
        val rtu = Rtu()
        val conn = SimulatedConnection(5, rtu)
        conn.connect(0)
        run(conn, 0, 200)
        conn.wire.cut = true
        val id = conn.setpoint(6001, 30f, 300)!!
        run(conn, 300, 16_000, 100)
        assertFalse(conn.up)
        assertEquals(CommandPhase.TIMED_OUT, conn.centre.command(id)!!.phase)
        assertNull(conn.setpoint(6001, 30f, 16_000))
        conn.wire.cut = false
        run(conn, 16_000, 60_000, 100)
        assertTrue(conn.up)
        assertEquals(1, conn.closures)
        assertEquals(0f, rtu.setpoint)
    }

    @Test
    fun `spontaneous values update the control centre`() {
        val rtu = Rtu()
        val conn = SimulatedConnection(5, rtu)
        conn.connect(0)
        run(conn, 0, 200)
        conn.reportSpontaneous(listOf(InfoObject.ShortFloat(1001, 3.5f, Quality.INVALID)), 300)
        run(conn, 300, 400)
        val p = conn.centre.point(5, 1001)!!
        assertEquals(Cot.SPONTANEOUS, p.cause)
        assertFalse(p.quality.good)
    }
}
