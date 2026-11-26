package de.gridbridge.lab

import de.gridbridge.assistant.FactSheet
import de.gridbridge.assistant.Json
import de.gridbridge.assistant.TemplateExplainer
import java.time.Instant
import java.util.Locale
import kotlin.math.sqrt

data class Stat(val mean: Double, val sd: Double) {
    companion object {
        fun of(xs: List<Double>): Stat {
            if (xs.isEmpty()) return Stat(Double.NaN, 0.0)
            val m = xs.average()
            val sd = if (xs.size < 2) 0.0 else sqrt(xs.sumOf { (it - m) * (it - m) } / (xs.size - 1))
            return Stat(m, sd)
        }
    }
}

/** Results of every design over a set of seeds, aggregated the same way for dev and held-out. */
class Summary(val split: String, val runs: List<RunResult>, val designs: List<Design>) {
    fun of(design: String) = runs.filter { it.design == design }

    fun stat(design: String, f: (RunResult) -> Double) = Stat.of(of(design).map(f))

    fun pooledDetection(design: String, kind: String? = null): List<Int> =
        of(design).flatMap { r -> if (kind == null) r.detectionMinutes else r.detectionByKind.getValue(kind).detectionMinutes }.sorted()

    fun faults(design: String, kind: String? = null): Int = of(design).sumOf { r -> if (kind == null) r.faults else r.detectionByKind.getValue(kind).faults }

    fun percentile(xs: List<Int>, p: Double): Int? = if (xs.isEmpty()) null else xs[((p / 100.0) * (xs.size - 1)).toInt()]

    fun toJson(): String {
        val days = runs.first().days
        val body =
            designs.map { d ->
                val det = pooledDetection(d.name)
                mapOf(
                    "design" to d.name,
                    "label" to d.label,
                    "seeds" to of(d.name).map { it.seed },
                    "imbalanceMwh" to stat(d.name) { it.imbalanceMwh }.json(),
                    "imbalanceCostEur" to stat(d.name) { it.imbalanceCostEur }.json(),
                    "imbalanceSharePct" to stat(d.name) { 100 * it.imbalanceMwh / it.scheduledMwh }.json(),
                    "missedSetpoints" to stat(d.name) { it.missedSetpoints.toDouble() }.json(),
                    "unsafeCommands" to stat(d.name) { it.unsafeCommands.toDouble() }.json(),
                    "unsafeByKind" to UnsafeKind.entries.associate { k -> k.name to of(d.name).sumOf { it.unsafeByKind[k.name] ?: 0 } },
                    "protectiveTrips" to stat(d.name) { it.protectiveTrips.toDouble() }.json(),
                    "commandsPerDay" to stat(d.name) { it.commandsSent.toDouble() / it.days }.json(),
                    "wireKbPerDay" to stat(d.name) { it.wireKiloBytes / it.days }.json(),
                    "faults" to faults(d.name),
                    "faultsDetected" to det.size,
                    "detectionMedianMin" to (if (d.monitoring == Monitoring.NONE) null else percentile(det, 50.0)),
                    "detectionP95Min" to (if (d.monitoring == Monitoring.NONE) null else percentile(det, 95.0)),
                    "detectionByKind" to FaultKind.entries.associate { k ->
                        val dk = pooledDetection(d.name, k.name)
                        k.name to mapOf("faults" to faults(d.name, k.name), "detected" to dk.size, "medianMin" to percentile(dk, 50.0))
                    },
                )
            }
        val incidents =
            of("platform").flatMap { it.incidents }.sortedByDescending { kotlin.math.abs(it.deviationMwh) * it.priceEurMwh }.take(4).map { inc ->
                val facts = factSheet(inc)
                mapOf(
                    "interval" to Instant.ofEpochMilli(inc.intervalStart).toString(),
                    "deviationMwh" to round(inc.deviationMwh, 2),
                    "priceEurMwh" to round(inc.priceEurMwh, 1),
                    "explanation" to TemplateExplainer.explain(facts).text,
                )
            }
        return toJson(mapOf("split" to split, "days" to days, "generatedBy" to "./gradlew lab --args=$split", "designs" to body, "platformIncidents" to incidents))
    }

    /** The README results block. Generated, never edited by hand. */
    fun markdown(): String {
        val n = of(designs.first().name).size
        val days = runs.first().days
        val sb = StringBuilder()
        val per = if (days == 365) "yr" else "$days d"
        sb.append("${split.replaceFirstChar { it.uppercase() }} run: $n seeds × $days days, one-minute steps, every value and set-point an encoded IEC 104 APDU. Mean ± sd across seeds.\n\n")
        sb.append("| Design | Imbalance energy (MWh/$per) | Imbalance cost (€k/$per, simulated) | Unsafe commands | Protective trips | Missed set-points | Faults detected | Detection median / p95 |\n")
        sb.append("|---|---:|---:|---:|---:|---:|---:|---:|\n")
        for (d in designs) {
            val det = pooledDetection(d.name)
            val f = faults(d.name)
            val detection = "${percentile(det, 50.0) ?: "—"} / ${percentile(det, 95.0) ?: "—"} min"
            val detected = "%.0f %%".format(Locale.ROOT, 100.0 * det.size / f.coerceAtLeast(1))
            sb.append("| ${d.label} | ${fmt(stat(d.name) { it.imbalanceMwh }, 0)} | ${fmt(stat(d.name) { it.imbalanceCostEur / 1000 }, 0)} | ${fmt(stat(d.name) { it.unsafeCommands.toDouble() }, 0)} | ${fmt(stat(d.name) { it.protectiveTrips.toDouble() }, 0)} | ${fmt(stat(d.name) { it.missedSetpoints.toDouble() }, 0)} | $detected | $detection |\n")
        }
        val base = stat("polling") { it.imbalanceMwh }.mean
        val plat = stat("platform") { it.imbalanceMwh }.mean
        val baseCost = stat("polling") { it.imbalanceCostEur }.mean
        val platCost = stat("platform") { it.imbalanceCostEur }.mean
        sb.append("\nPlatform vs status quo: imbalance energy ${pct(plat, base)}, imbalance cost ${pct(platCost, baseCost)}.\n\n")
        sb.append("Detection by fault kind (faults that started while the unit was healthy; median minutes to the first non-OK health state):\n\n")
        sb.append("| Design | " + FaultKind.entries.joinToString(" | ") { it.name.lowercase().replace('_', ' ') } + " |\n")
        sb.append("|---|" + FaultKind.entries.joinToString("") { "---:|" } + "\n")
        for (d in designs) {
            sb.append("| ${d.label} | ")
            sb.append(FaultKind.entries.joinToString(" | ") { k ->
                val dk = pooledDetection(d.name, k.name)
                val fk = faults(d.name, k.name)
                "${dk.size}/$fk" + (percentile(dk, 50.0)?.let { ", $it min" } ?: "")
            })
            sb.append(" |\n")
        }
        return sb.toString()
    }

    private fun pct(x: Double, base: Double) = "%+.0f %%".format(Locale.ROOT, 100 * (x - base) / base)

    private fun fmt(s: Stat, digits: Int) = "%,.${digits}f ± %,.${digits}f".format(Locale.ROOT, s.mean, s.sd)

    private fun Stat.json() = mapOf("mean" to round(mean, 2), "sd" to round(sd, 2))

    companion object {
        fun factSheet(inc: Incident): FactSheet =
            FactSheet(
                intervalStart = Instant.ofEpochMilli(inc.intervalStart),
                deviationMwh = inc.deviationMwh,
                priceEurMwh = inc.priceEurMwh,
                events = inc.faults.map { f ->
                    "${f.plantId} ${f.kind.name.lowercase().replace('_', ' ')} from ${FactSheet.TIME.format(Instant.ofEpochMilli(f.start))} for ${(f.end - f.start) / MINUTE} min"
                },
                unitStates = inc.health.filterValues { it.name != "OK" }.mapValues { it.value.name.lowercase().replace('_', ' ') },
                interlocks = inc.interlocks,
            )
    }
}

fun round(x: Double, digits: Int): Double {
    if (x.isNaN()) return x
    val f = Math.pow(10.0, digits.toDouble())
    return Math.round(x * f) / f
}

fun toJson(v: Any?, indent: String = ""): String =
    when (v) {
        null -> "null"
        is String -> Json.str(v)
        is Double -> if (v.isNaN() || v.isInfinite()) "null" else if (v == Math.floor(v) && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString()
        is Number, is Boolean -> v.toString()
        is Map<*, *> -> if (v.isEmpty()) "{}" else v.entries.joinToString(",\n", "{\n", "\n$indent}") { (k, x) -> "$indent  ${Json.str(k.toString())}: ${toJson(x, "$indent  ")}" }
        is Iterable<*> -> {
            val items = v.toList()
            if (items.all { it == null || it is Number || it is String && it.length < 12 }) items.joinToString(", ", "[", "]") { toJson(it) }
            else items.joinToString(",\n", "[\n", "\n$indent]") { "$indent  " + toJson(it, "$indent  ") }
        }
        else -> Json.str(v.toString())
    }
