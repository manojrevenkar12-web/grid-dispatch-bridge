package de.gridbridge.iec104

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TcpTransportTest {
    private fun waitFor(timeoutMillis: Long = 5_000, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMillis
        while (!condition()) {
            if (System.currentTimeMillis() > until) throw AssertionError("condition not met within $timeoutMillis ms")
            Thread.sleep(10)
        }
    }

    @Test
    fun `set-point over a real localhost socket`() {
        var applied = 0f
        val table =
            object : PointTable {
                override fun snapshot(now: Long) = listOf<InfoObject>(InfoObject.ShortFloat(1001, applied))

                override fun isSetpoint(ioa: Int) = ioa == 6001

                override fun isSwitch(ioa: Int) = false

                override fun applySetpoint(ioa: Int, value: Float, now: Long): Boolean {
                    applied = value
                    return true
                }

                override fun applySwitch(ioa: Int, on: Boolean, now: Long) = false
            }
        Iec104Server(0, Outstation(9, table)).start().use { server ->
            Iec104Client("127.0.0.1", server.boundPort, 9).use { client ->
                waitFor { client.state == LinkState.STARTED && client.centre.point(9, 1001) != null }
                val id = client.setpoint(6001, 17.5f)
                waitFor { synchronized(client.centre) { client.centre.command(id)!!.phase == CommandPhase.TERMINATED } }
                assertEquals(17.5f, applied)
            }
        }
    }
}
