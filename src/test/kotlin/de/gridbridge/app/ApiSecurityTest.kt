package de.gridbridge.app

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ApiSecurityTest(@Autowired private val mvc: MockMvc) {
    private val schedule =
        """{"intervalStart":"2026-11-26T12:00:00Z","portfolioMw":100.0,"units":{"bess-hh-01":10.0,"hydro-01":30.0,"wind-nord-01":40.0,"solar-ost-01":20.0}}"""

    @Test
    fun `anonymous callers are rejected, health is open`() {
        mvc.get("/api/plants").andExpect { status { isUnauthorized() } }
        mvc.get("/actuator/health").andExpect { status { isOk() } }
    }

    @Test
    fun `a viewer reads but cannot send a set-point or a schedule`() {
        mvc.get("/api/plants") { with(httpBasic("viewer", "v")) }.andExpect {
            status { isOk() }
            jsonPath("$.length()") { value(4) }
            jsonPath("$[0].health") { value("LINK_DOWN") }
        }
        mvc.post("/api/plants/bess-hh-01/setpoint") {
            with(httpBasic("viewer", "v"))
            contentType = MediaType.APPLICATION_JSON
            content = """{"mw":10}"""
        }.andExpect { status { isForbidden() } }
        mvc.post("/api/schedules") {
            with(httpBasic("viewer", "v"))
            contentType = MediaType.APPLICATION_JSON
            content = schedule
        }.andExpect { status { isForbidden() } }
    }

    @Test
    fun `a trader submits a schedule, a bad one is refused`() {
        mvc.post("/api/schedules") {
            with(httpBasic("trader", "t"))
            contentType = MediaType.APPLICATION_JSON
            content = schedule
        }.andExpect { status { isAccepted() } }
        mvc.post("/api/schedules") {
            with(httpBasic("trader", "t"))
            contentType = MediaType.APPLICATION_JSON
            content = schedule.replace("12:00:00Z", "12:07:00Z")
        }.andExpect { status { isBadRequest() } }
    }

    @Test
    fun `a dispatcher's set-point to an unreachable plant is refused, not queued`() {
        mvc.post("/api/plants/bess-hh-01/setpoint") {
            with(httpBasic("dispatcher", "d"))
            contentType = MediaType.APPLICATION_JSON
            content = """{"mw":10}"""
        }.andExpect {
            status { isConflict() }
            jsonPath("$.status") { value("link-down") }
        }
        mvc.post("/api/plants/nope/setpoint") {
            with(httpBasic("dispatcher", "d"))
            contentType = MediaType.APPLICATION_JSON
            content = """{"mw":10}"""
        }.andExpect { status { isNotFound() } }
    }
}
