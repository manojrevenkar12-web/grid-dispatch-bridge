package de.gridbridge.assistant

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

class DeskAssistantTest {
    private val facts =
        FactSheet(
            Instant.parse("2026-05-15T19:45:00Z"),
            deviationMwh = -9.17,
            priceEurMwh = 700.8,
            events = listOf("hydro-01 trip from 18:09 for 299 min"),
            unitStates = mapOf("hydro-01" to "not ready"),
            interlocks = listOf("bess-hh-01: SOC_FLOOR (asked 30.0, sent 12.4)"),
        )

    @Test
    fun `template states the facts and nothing else`() {
        val e = TemplateExplainer.explain(facts)
        assertEquals("template", e.source)
        assertTrue(e.text.contains("short by 9.2 MWh"))
        assertTrue(e.text.contains("hydro-01 trip from 18:09 for 299 min"))
        assertTrue(Grounding.check(e.text, facts).isEmpty(), Grounding.check(e.text, facts).toString())
    }

    @Test
    fun `a grounded model draft is used`() {
        val draft = "Between 19:45 and 20:00 the portfolio was short by 9.2 MWh because hydro-01 had tripped at 18:09; the battery bess-hh-01 was held at its SoC floor."
        val e = ClaudeExplainer("key", transport = { response(draft) }).explain(facts)
        assertTrue(e.source.startsWith("model:"))
        assertEquals(draft, e.text)
    }

    @Test
    fun `a draft with an invented number or unit falls back to the template`() {
        val invented = ClaudeExplainer("key", transport = { response("Short by 12 MWh because wind-nord-01 underperformed.") }).explain(facts)
        assertTrue(invented.source.startsWith("template (model draft rejected"))
        assertNotNull(invented.rejectedDraft)
        val down = ClaudeExplainer("key", transport = { throw java.io.IOException("offline") }).explain(facts)
        assertTrue(down.source.contains("model unavailable"))
    }

    @Test
    fun `request body is valid JSON with the prompt escaped`() {
        val body = ClaudeExplainer.requestBody("m", "say \"hi\"\nnow")
        assertTrue(body.contains("\\\"hi\\\"\\nnow"))
        assertEquals("a\"b\nc", ClaudeExplainer.extractText("""{"content":[{"type":"text","text":"a\"b\nc"}]}"""))
    }

    private fun response(text: String) = """{"id":"x","content":[{"type":"text","text":${Json.str(text)}}]}"""
}
