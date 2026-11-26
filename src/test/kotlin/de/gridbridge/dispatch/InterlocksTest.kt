package de.gridbridge.dispatch

import de.gridbridge.iec104.PointValue
import de.gridbridge.iec104.Quality
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InterlocksTest {
    private val battery = Portfolio.default.first { it.kind == PlantKind.BATTERY }
    private val hydro = Portfolio.default.first { it.kind == PlantKind.HYDRO }

    private fun pv(v: Double) = PointValue(v, Quality.GOOD, 0, 3, 0)

    private fun view(spec: PlantSpec, power: Double, soc: Double) = PlantView(spec, true, pv(power), pv(soc), null, pv(1.0))

    private fun check(spec: PlantSpec, power: Double, soc: Double, request: Double, run: RunState? = null, now: Long = 0) =
        Interlocks.check(spec, view(spec, power, soc), Health.OK, request, run, horizonMinutes = 15.0, rampMinutes = 1.0, now = now)

    @Test
    fun `an unhealthy unit gets no command at all`() {
        val d = Interlocks.check(battery, view(battery, 0.0, 50.0), Health.STALE, 20.0, null, 15.0, 1.0, 0)
        assertNull(d.allowedMw)
        assertEquals(listOf(InterlockRule.HEALTH), d.rules)
    }

    @Test
    fun `ramp limits the step per decision`() {
        val d = check(battery, power = 0.0, soc = 50.0, request = 40.0)
        assertEquals(25.0, d.allowedMw!!, 1e-9)
        assertTrue(InterlockRule.RAMP in d.rules)
    }

    @Test
    fun `discharge is limited to the energy above the SoC floor over the horizon`() {
        // 12 % SoC of 100 MWh = 2 MWh above the 10 % floor; over 15 min that is 8 MW.
        val d = check(battery, power = 10.0, soc = 12.0, request = 20.0)
        assertEquals(8.0, d.allowedMw!!, 1e-9)
        assertTrue(InterlockRule.SOC_FLOOR in d.rules)
        assertEquals(0.0, check(battery, power = 0.0, soc = 9.0, request = 20.0).allowedMw!!, 1e-9)
    }

    @Test
    fun `charge is limited below the SoC ceiling, with charging losses`() {
        // 88 % -> 2 MWh of room; over 15 min at 90 % efficiency: 2 * 4 / 0.9 = 8.9 MW.
        val d = check(battery, power = -10.0, soc = 88.0, request = -20.0)
        assertEquals(-8.9, d.allowedMw!!, 1e-9)
        assertTrue(InterlockRule.SOC_CEILING in d.rules)
    }

    @Test
    fun `nameplate limits always apply`() {
        val d = check(battery, power = 45.0, soc = 50.0, request = 70.0)
        assertEquals(50.0, d.allowedMw!!, 1e-9)
        assertTrue(InterlockRule.LIMITS in d.rules)
    }

    @Test
    fun `hydro keeps running until its minimum run time is over`() {
        val started = RunState(running = true, sinceMillis = 0)
        val early = check(hydro, power = 6.0, soc = 50.0, request = 0.0, run = started, now = 30 * 60_000)
        assertEquals(Interlocks.MIN_GENERATION_MW, early.allowedMw!!, 1e-9)
        assertTrue(InterlockRule.MIN_RUN in early.rules)
        val later = check(hydro, power = 6.0, soc = 50.0, request = 0.0, run = started, now = 61 * 60_000)
        assertEquals(0.0, later.allowedMw!!, 1e-9)
    }

    @Test
    fun `hydro does not restart inside its minimum down time`() {
        val stopped = RunState(running = false, sinceMillis = 0)
        val d = check(hydro, power = 0.0, soc = 50.0, request = 8.0, run = stopped, now = 10 * 60_000)
        assertEquals(0.0, d.allowedMw!!, 1e-9)
        assertTrue(InterlockRule.MIN_DOWN in d.rules)
    }

    @Test
    fun `an untrusted battery is walked to zero one ramp step at a time`() {
        assertEquals(15.0, Interlocks.safeHold(battery, Health.STALE, linkUp = true, lastSentMw = 40.0, rampMinutes = 1.0)!!, 1e-9)
        assertEquals(0.0, Interlocks.safeHold(battery, Health.FROZEN_SUSPECT, linkUp = true, lastSentMw = 15.0, rampMinutes = 1.0)!!, 1e-9)
        assertEquals(-5.0, Interlocks.safeHold(battery, Health.STALE, linkUp = true, lastSentMw = -30.0, rampMinutes = 1.0)!!, 1e-9)
        assertNull(Interlocks.safeHold(battery, Health.STALE, linkUp = true, lastSentMw = 0.0, rampMinutes = 1.0))
        assertNull(Interlocks.safeHold(battery, Health.NOT_READY, linkUp = true, lastSentMw = 20.0, rampMinutes = 1.0))
        assertNull(Interlocks.safeHold(battery, Health.STALE, linkUp = false, lastSentMw = 20.0, rampMinutes = 1.0))
        assertNull(Interlocks.safeHold(hydro, Health.STALE, linkUp = true, lastSentMw = 20.0, rampMinutes = 1.0))
    }
}
