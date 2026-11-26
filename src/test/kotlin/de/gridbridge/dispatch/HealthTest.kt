package de.gridbridge.dispatch

import de.gridbridge.iec104.CommandPhase
import de.gridbridge.iec104.CommandStatus
import de.gridbridge.iec104.PointValue
import de.gridbridge.iec104.Quality
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HealthTest {
    private val battery = Portfolio.default.first { it.kind == PlantKind.BATTERY }
    private val wind = Portfolio.default.first { it.kind == PlantKind.WIND }

    private fun view(power: PointValue?, soc: PointValue? = PointValue(50.0, Quality.GOOD, 0, 3, 0), ready: Double = 1.0, link: Boolean = true) =
        PlantView(battery, link, power, soc, null, PointValue(ready, Quality.GOOD, 0, 3, 0))

    @Test
    fun `link and ready flag come first`() {
        val m = HealthMonitor()
        assertEquals(Health.LINK_DOWN, m.assess(view(null, link = false), 0))
        assertEquals(Health.NOT_READY, m.assess(view(PointValue(0.0, Quality.GOOD, 0, 3, 0), ready = 0.0), 0))
    }

    @Test
    fun `a fresh frame with an old time tag is stale`() {
        val m = HealthMonitor()
        val now = 10 * 60_000L
        val frozen = PointValue(3.0, Quality.GOOD, receivedAt = now, cause = 3, sourceTime = now - 4 * 60_000)
        val soc = PointValue(50.0, Quality.GOOD, now, 3, now)
        assertEquals(Health.STALE, m.assess(view(frozen, soc), now))
        assertEquals(Health.OK, m.assess(view(frozen.copy(sourceTime = now - 60_000), soc), now))
    }

    @Test
    fun `invalid quality is stale even when recent`() {
        val m = HealthMonitor()
        assertEquals(Health.STALE, m.assess(view(PointValue(3.0, Quality.INVALID, 0, 3, 0)), 1_000))
    }

    @Test
    fun `basic monitoring only sees link and ready flag`() {
        val m = HealthMonitor(HealthConfig(basic = true))
        assertEquals(Health.OK, m.assess(view(PointValue(3.0, Quality.INVALID, 0, 3, 0)), 10_000_000))
    }

    @Test
    fun `a confirmed step that never shows up in later readings raises a frozen suspicion, which expires`() {
        val m = HealthMonitor()
        m.onCommand(battery.id, battery.kind, CommandStatus(1, 11, 6001, 20f, CommandPhase.CONFIRMED, 0, 0), measuredMw = 0.0)
        val soc = PointValue(50.0, Quality.GOOD, 0, 20, null)
        // A polled reading (no time tag) 60 s after the confirmation is too early to judge.
        assertEquals(Health.OK, m.assess(view(PointValue(0.0, Quality.GOOD, 60_000, 20), soc.copy(receivedAt = 60_000)), 60_000))
        assertEquals(Health.FROZEN_SUSPECT, m.assess(view(PointValue(0.0, Quality.GOOD, 120_000, 20), soc.copy(receivedAt = 120_000)), 120_000))
        assertEquals(Health.OK, m.assess(view(PointValue(0.0, Quality.GOOD, 1_921_000, 20), soc.copy(receivedAt = 1_921_000)), 1_921_000))
    }

    @Test
    fun `a unit that moves clears the expectation`() {
        val m = HealthMonitor()
        m.onCommand(battery.id, battery.kind, CommandStatus(1, 11, 6001, 20f, CommandPhase.CONFIRMED, 0, 0), measuredMw = 0.0)
        val soc = PointValue(50.0, Quality.GOOD, 120_000, 20, null)
        assertEquals(Health.OK, m.assess(view(PointValue(19.6, Quality.GOOD, 120_000, 20), soc), 120_000))
    }

    @Test
    fun `renewable caps do not create plausibility expectations, failed commands hold for a while`() {
        val m = HealthMonitor()
        m.onCommand(wind.id, wind.kind, CommandStatus(1, 13, 6001, 80f, CommandPhase.CONFIRMED, 0, 0), measuredMw = 20.0)
        val w = PlantView(wind, true, PointValue(20.0, Quality.GOOD, 200_000, 3, 200_000), null, null, PointValue(1.0, Quality.GOOD, 0, 3, 0))
        assertEquals(Health.OK, m.assess(w, 200_000))
        m.onCommand(wind.id, wind.kind, CommandStatus(2, 13, 6001, 50f, CommandPhase.REJECTED, 200_000, 200_000, "negative confirmation"), 20.0)
        assertEquals(Health.COMMAND_FAILED, m.assess(w, 300_000))
        assertEquals(Health.OK, m.assess(w.copy(power = w.power!!.copy(receivedAt = 900_000, sourceTime = 900_000)), 900_000))
    }
}
