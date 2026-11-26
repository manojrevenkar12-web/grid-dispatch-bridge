package de.gridbridge.lab

import de.gridbridge.dispatch.Portfolio
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

class LabTest {
    @Test
    fun `same seed gives the same world and the same result`() {
        val a = LabRun(World(Portfolio.default, 42, days = 3), Design.named("platform")).run()
        val b = LabRun(World(Portfolio.default, 42, days = 3), Design.named("platform")).run()
        assertEquals(a.imbalanceMwh, b.imbalanceMwh, 0.0)
        assertEquals(a.commandsSent, b.commandsSent)
    }

    @Test
    fun `every design meets the same faults`() {
        val w = World(Portfolio.default, 5, days = 10)
        val results = Design.all.map { LabRun(w, it).run() }
        assertEquals(1, results.map { it.faults + it.maskedFaults }.toSet().size)
    }

    @Test
    fun `a frozen acquisition is caught by time tags but not by basic monitoring`() {
        val w = World(Portfolio.default, 11, days = 30, faultRate = 2.0)
        val platform = LabRun(w, Design.named("platform")).run().detectionByKind.getValue("FREEZE")
        val event = LabRun(w, Design.named("event")).run().detectionByKind.getValue("FREEZE")
        assertTrue(platform.faults > 0)
        assertEquals(platform.faults, platform.detectionMinutes.size)
        assertTrue(platform.detectionMinutes.all { it <= 5 }, platform.detectionMinutes.toString())
        assertEquals(0, event.detectionMinutes.size)
    }

    @Test
    fun `the platform never sends a unit outside its limits in a short run and beats the status quo`() {
        val w = World(Portfolio.default, 7, days = 14)
        val platform = LabRun(w, Design.named("platform")).run()
        val base = LabRun(w, Design.named("polling")).run()
        assertEquals(0, platform.unsafeCommands)
        assertTrue(base.unsafeCommands > 0)
        assertTrue(platform.imbalanceMwh < base.imbalanceMwh)
    }

    @Test
    fun `check catches a hand-edited README and a changed result`() {
        val root = Files.createTempDirectory("lab").toFile()
        File(root, "reports").mkdirs()
        File(root, "lab").mkdirs()
        File(root, "dashboard/public/data").mkdirs()
        val json = "{\"x\": 1}\n"
        File(root, "reports/heldout.json").writeText(json)
        File(root, "reports/heldout.md").writeText("| a | b |\n")
        File(root, "dashboard/public/data/results.json").writeText(json)
        File(root, "lab/heldout.lock").writeText("run now\nsha256 ${Lab.sha256(json)}\n")
        File(root, "README.md").writeText("x\n${Lab.BEGIN}\n| a | b |\n${Lab.END}\n")
        assertTrue(Lab.check(root).isEmpty(), Lab.check(root).toString())
        File(root, "README.md").writeText("x\n${Lab.BEGIN}\n| a | c |\n${Lab.END}\n")
        assertEquals(1, Lab.check(root).size)
        File(root, "reports/heldout.json").writeText("{\"x\": 2}\n")
        assertEquals(3, Lab.check(root).size)
    }
}
