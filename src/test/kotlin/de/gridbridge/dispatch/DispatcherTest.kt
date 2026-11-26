package de.gridbridge.dispatch

import de.gridbridge.iec104.PointValue
import de.gridbridge.iec104.Quality
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DispatcherTest {
    private val specs = Portfolio.default
    private fun pv(v: Double) = PointValue(v, Quality.GOOD, 0, 3, 0)

    private fun views(batteryPower: Double = 0.0, soc: Double = 50.0, wind: Double = 30.0, solar: Double = 10.0, hydro: Double = 20.0) =
        specs.associate { s ->
            s.id to when (s.kind) {
                PlantKind.BATTERY -> PlantView(s, true, pv(batteryPower), pv(soc), null, pv(1.0))
                PlantKind.HYDRO -> PlantView(s, true, pv(hydro), pv(50.0), null, pv(1.0))
                PlantKind.WIND -> PlantView(s, true, pv(wind), null, pv(wind), pv(1.0))
                PlantKind.SOLAR -> PlantView(s, true, pv(solar), null, pv(solar), pv(1.0))
            }
        }

    private fun plan(total: Double) = IntervalPlan(0, total, mapOf("bess-hh-01" to 0.0, "hydro-01" to 20.0, "wind-nord-01" to 40.0, "solar-ost-01" to 10.0))

    private val ok = specs.associate { it.id to Health.OK }

    @Test
    fun `the battery covers a wind shortfall first`() {
        // Plan says 70 MW; wind delivers 30 instead of 40, so 10 MW are missing.
        val orders = Dispatcher(specs).decide(plan(70.0), views(), ok, 0, intervalStart = true)
        assertEquals(10.0, orders.first { it.plantId == "bess-hh-01" }.mw, 1e-9)
        assertEquals(20.0, orders.first { it.plantId == "hydro-01" }.mw, 1e-9)
    }

    @Test
    fun `hydro takes what the battery cannot`() {
        // Battery near its floor: only a little discharge is allowed, hydro ramps for the rest.
        val orders = Dispatcher(specs).decide(plan(80.0), views(soc = 11.0), ok, 0, intervalStart = true)
        val bess = orders.first { it.plantId == "bess-hh-01" }.mw
        val hydro = orders.first { it.plantId == "hydro-01" }.mw
        assertEquals(4.0, bess, 1e-9)
        assertEquals(28.0, hydro, 1e-9) // ramp-limited: 20 + 8
    }

    @Test
    fun `an unhealthy battery is planned at its measured power and gets no command`() {
        val health = ok + ("bess-hh-01" to Health.STALE)
        val orders = Dispatcher(specs).decide(plan(70.0), views(batteryPower = 5.0), health, 0, intervalStart = true)
        assertTrue(orders.none { it.plantId == "bess-hh-01" })
        assertEquals(25.0, orders.first { it.plantId == "hydro-01" }.mw, 1e-9)
    }

    @Test
    fun `surplus with a full battery curtails wind`() {
        val orders = Dispatcher(specs).decide(plan(30.0), views(soc = 90.0, wind = 60.0, hydro = 0.0), ok, 0, intervalStart = true)
        val wind = orders.first { it.plantId == "wind-nord-01" }
        assertTrue(wind.mw < 60.0, "wind cap ${wind.mw}")
        assertTrue(wind.reason.startsWith("curtail"))
    }

    @Test
    fun `no command when the change is below the threshold`() {
        val d = Dispatcher(specs)
        d.decide(plan(70.0), views(), ok, 0, intervalStart = true)
        val again = d.decide(plan(70.2), views(), ok, 60_000, intervalStart = false)
        assertTrue(again.none { it.plantId == "bess-hh-01" })
    }

    @Test
    fun `without interlocks the optimiser asks for whatever closes the gap`() {
        val orders = Dispatcher(specs, DispatchConfig(interlocks = false)).decide(plan(110.0), views(soc = 11.0), ok, 0, intervalStart = true)
        assertEquals(50.0, orders.first { it.plantId == "bess-hh-01" }.mw, 1e-9)
    }

    @Test
    fun `a battery that turns stale gets a safe hold instead of silence`() {
        val d = Dispatcher(specs)
        assertEquals(10.0, d.decide(plan(70.0), views(), ok, 0, intervalStart = true).first { it.plantId == "bess-hh-01" }.mw, 1e-9)
        val stale = ok + ("bess-hh-01" to Health.STALE)
        val hold = d.decide(plan(70.0), views(), stale, 60_000, intervalStart = false).first { it.plantId == "bess-hh-01" }
        assertEquals(0.0, hold.mw, 1e-9)
        assertTrue(hold.reason.startsWith("safe-hold"))
        assertTrue(d.decide(plan(70.0), views(), stale, 120_000, intervalStart = false).none { it.plantId == "bess-hh-01" })
    }
}
