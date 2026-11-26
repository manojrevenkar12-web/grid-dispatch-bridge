package de.gridbridge.assistant

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** One fact the explanation may use. The assistant may not state anything that is not in here. */
data class Fact(val label: String, val value: String)

/**
 * What code established about one deviating delivery interval. Built from the command log,
 * the health monitor and the fault/interlock records, never from a model.
 */
data class FactSheet(
    val intervalStart: Instant,
    val deviationMwh: Double,
    /** Imbalance price, when one is known (the lab simulates one; live, settlement prices come later). */
    val priceEurMwh: Double?,
    val events: List<String>,
    val unitStates: Map<String, String>,
    val interlocks: List<String>,
) {
    val costEur: Double? get() = priceEurMwh?.let { abs(deviationMwh) * it }

    fun facts(): List<Fact> =
        buildList {
            add(Fact("interval", FMT.format(intervalStart) + "–" + TIME.format(intervalStart.plusSeconds(900))))
            add(Fact("deviation_mwh", "%.1f".format(Locale.ROOT, deviationMwh)))
            add(Fact("direction", if (deviationMwh < 0) "short" else "long"))
            priceEurMwh?.let { add(Fact("price_eur_mwh", "%.0f".format(Locale.ROOT, it))) }
            costEur?.let { add(Fact("cost_eur", "%.0f".format(Locale.ROOT, it))) }
            events.forEach { add(Fact("event", it)) }
            unitStates.forEach { (k, v) -> add(Fact("unit_state", "$k: $v")) }
            interlocks.forEach { add(Fact("interlock", it)) }
        }

    companion object {
        val FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy HH:mm", Locale.ENGLISH).withZone(ZoneId.of("UTC"))
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH).withZone(ZoneId.of("UTC"))
    }
}

data class Explanation(val text: String, val source: String, val rejectedDraft: String? = null)

/** Read-only: an explainer gets a fact sheet and returns text. It has no way to send a command. */
fun interface DeviationExplainer {
    fun explain(facts: FactSheet): Explanation
}

/** Deterministic wording of the facts. Always available; also the fallback when a model draft fails the check. */
object TemplateExplainer : DeviationExplainer {
    override fun explain(facts: FactSheet): Explanation {
        val f = facts.facts().associate { it.label to it.value }
        val sb = StringBuilder()
        sb.append("${f["interval"]} UTC: portfolio ${f["direction"]} by ${"%.1f".format(Locale.ROOT, abs(facts.deviationMwh))} MWh")
        if (f["cost_eur"] != null) sb.append(", about €${f["cost_eur"]} at €${f["price_eur_mwh"]}/MWh (simulated price)")
        sb.append(". ")
        if (facts.events.isEmpty()) sb.append("No fault was active; the gap is forecast error the flexible units could not cover. ")
        else sb.append("Active then: ${facts.events.joinToString("; ")}. ")
        if (facts.unitStates.isNotEmpty()) sb.append("Units not available to re-dispatch: ${facts.unitStates.entries.joinToString(", ") { "${it.key} (${it.value})" }}. ")
        if (facts.interlocks.isNotEmpty()) sb.append("Interlocks that narrowed set-points: ${facts.interlocks.joinToString("; ")}.")
        return Explanation(sb.toString().trim(), "template")
    }
}

/**
 * Asks a Claude model to phrase the facts for the dispatch desk, then checks the draft: every
 * number and every unit id in it must appear in the fact sheet. A draft that fails is discarded
 * and the template text is returned, with the draft kept for review.
 */
class ClaudeExplainer(
    private val apiKey: String,
    private val model: String = "claude-sonnet-5-5",
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(),
    private val transport: (String) -> String = { body -> post(http, apiKey, body) },
) : DeviationExplainer {
    override fun explain(facts: FactSheet): Explanation {
        val prompt =
            buildString {
                append("You explain one 15-minute imbalance to a power dispatch desk. Use only these facts, ")
                append("in at most three sentences, plain English, no advice to trade. Do not add numbers that are not in the facts.\n")
                facts.facts().forEach { append("- ${it.label}: ${it.value}\n") }
            }
        val draft =
            runCatching { extractText(transport(requestBody(model, prompt))) }.getOrElse {
                return TemplateExplainer.explain(facts).copy(source = "template (model unavailable: ${it.javaClass.simpleName})")
            }
        val problems = Grounding.check(draft, facts)
        return if (problems.isEmpty()) Explanation(draft.trim(), "model:$model")
        else TemplateExplainer.explain(facts).copy(source = "template (model draft rejected: ${problems.first()})", rejectedDraft = draft)
    }

    companion object {
        fun requestBody(model: String, prompt: String): String =
            """{"model":${Json.str(model)},"max_tokens":300,"messages":[{"role":"user","content":${Json.str(prompt)}}]}"""

        /** Pulls the first text block out of a Messages API response without a JSON library. */
        fun extractText(response: String): String {
            val key = "\"text\":"
            val i = response.indexOf(key)
            require(i >= 0) { "no text block in response" }
            return Json.readString(response, response.indexOf('"', i + key.length))
        }

        private fun post(http: HttpClient, apiKey: String, body: String): String {
            val req =
                HttpRequest.newBuilder(URI.create("https://api.anthropic.com/v1/messages"))
                    .timeout(Duration.ofSeconds(30))
                    .header("x-api-key", apiKey)
                    .header("anthropic-version", "2023-06-01")
                    .header("content-type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build()
            val res = http.send(req, HttpResponse.BodyHandlers.ofString())
            check(res.statusCode() == 200) { "HTTP ${res.statusCode()}" }
            return res.body()
        }
    }
}

/** The grounding check: numbers and unit ids in a draft must come from the facts. */
object Grounding {
    private val NUMBER = Regex("""(?<![\w.])-?\d+(?:[.,]\d+)?""")
    private val UNIT = Regex("""\b[a-z]+(?:-[a-z0-9]+)+-\d{2}\b""")

    fun check(draft: String, facts: FactSheet): List<String> {
        val corpus = facts.facts().joinToString(" ") { it.value }
        // Signs are carried by words ("short", "long"), so magnitudes are allowed either way.
        val allowedNumbers = NUMBER.findAll(corpus).map { normalise(it.value).trimStart('-') }.toSet() + setOf("15", "3")
        val problems = mutableListOf<String>()
        for (m in NUMBER.findAll(draft)) {
            val n = normalise(m.value)
            if (n.trimStart('-') !in allowedNumbers) problems += "number ${m.value} is not in the facts"
        }
        for (m in UNIT.findAll(draft)) if (m.value !in corpus) problems += "unit ${m.value} is not in the facts"
        return problems
    }

    private fun normalise(s: String): String {
        val x = s.replace(',', '.')
        return if (x.contains('.')) x.trimEnd('0').trimEnd('.') else x
    }
}

/** Minimal JSON string helpers for the core module (the Spring app uses Jackson). */
object Json {
    fun str(s: String): String =
        buildString {
            append('"')
            for (c in s) {
                when (c) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
                }
            }
            append('"')
        }

    /** Reads a JSON string literal starting at the opening quote. */
    fun readString(src: String, start: Int): String {
        require(src[start] == '"')
        val sb = StringBuilder()
        var i = start + 1
        while (i < src.length) {
            val c = src[i]
            if (c == '"') return sb.toString()
            if (c == '\\') {
                i++
                when (val e = src[i]) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    'r' -> sb.append('\r')
                    'u' -> {
                        sb.append(src.substring(i + 1, i + 5).toInt(16).toChar())
                        i += 4
                    }
                    else -> sb.append(e)
                }
            } else {
                sb.append(c)
            }
            i++
        }
        error("unterminated string")
    }
}
