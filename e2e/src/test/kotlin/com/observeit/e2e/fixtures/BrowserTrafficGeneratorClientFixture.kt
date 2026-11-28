package com.observeit.e2e.fixtures

import com.observeit.e2e.config.E2eConfig
import java.time.Duration

class BrowserTrafficGeneratorClientFixture(
    private val http: HttpJsonClient,
    private val baseUrl: String = E2eConfig.BROWSER_TRAFFIC_GENERATOR_BASE_URL,
) {
    fun healthStatus(): String = http.getJson("$baseUrl/health").path("status").asString("")

    fun triggerScenario(scenario: String): JourneyOutcome {
        val body = http.postJson("$baseUrl/trigger/$scenario", timeout = TRIGGER_TIMEOUT)
        return JourneyOutcome(
            scenario = body.path("scenario").asString(""),
            status = body.path("status").asString(""),
            durationMs = body.path("durationMs").asLong(0L),
            error = body.path("error").asString(null),
        )
    }

    data class JourneyOutcome(val scenario: String, val status: String, val durationMs: Long, val error: String?)

    private companion object {
        val TRIGGER_TIMEOUT: Duration = Duration.ofSeconds(60)
    }
}
