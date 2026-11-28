package com.observeit.e2e.fixtures

import com.observeit.e2e.config.E2eConfig
import io.kotest.assertions.assertSoftly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotBeBlank
import org.awaitility.kotlin.atMost
import org.awaitility.kotlin.await
import org.awaitility.kotlin.untilAsserted
import java.time.Duration

object E2eSuiteHarness {
    val docker: DockerClientFixture = DockerClientFixture()
    private val http: HttpJsonClient = HttpJsonClient()
    val actuator: ActuatorClientFixture = ActuatorClientFixture(http)
    private val trafficGenerator: TrafficGeneratorClientFixture = TrafficGeneratorClientFixture(http)
    val storefront: StorefrontClientFixture = StorefrontClientFixture(http)
    val browserTrafficGenerator: BrowserTrafficGeneratorClientFixture = BrowserTrafficGeneratorClientFixture(http)
    val openSearch: OpenSearchClientFixture = OpenSearchClientFixture(http)
    val dashboards: DashboardsClientFixture = DashboardsClientFixture(http)
    val prometheus: PrometheusClientFixture = PrometheusClientFixture(http)

    val allScenarios: List<String> = listOf(
        "HAPPY_PATH",
        "LOW_STOCK_WARNING",
        "OUT_OF_STOCK",
        "PAYMENT_DECLINED",
        "PAYMENT_GATEWAY_TIMEOUT",
        "BUYER_CANCELLATION",
        "INVALID_STATE_TRANSITION",
    )

    private val stackReady: Unit by lazy {
        awaitStackReadiness()
    }

    private val triggeredHappyPathOrderId: String by lazy {
        ensureStackReady()
        triggerAllScenarios()
    }

    fun ensureStackReady() {
        stackReady
    }

    fun happyPathOrderId(): String = triggeredHappyPathOrderId

    private val LONG_READINESS_TIMEOUT: Duration = Duration.ofSeconds(120)
    private val SHORT_READINESS_TIMEOUT: Duration = Duration.ofSeconds(60)

    private fun awaitStackReadiness() {
        awaitReady(LONG_READINESS_TIMEOUT) { docker.containerHealthStatus("opensearch") shouldBe "healthy" }
        awaitReady(LONG_READINESS_TIMEOUT) { dashboards.overallStatusState() shouldBe "green" }
        awaitReady(SHORT_READINESS_TIMEOUT) { docker.containerHealthStatus("prometheus") shouldBe "healthy" }
        awaitReady(LONG_READINESS_TIMEOUT) { docker.containerHealthStatus("data-prepper") shouldBe "healthy" }
        awaitReady(SHORT_READINESS_TIMEOUT) { docker.containerStateStatus("otel-collector") shouldBe "running" }
        awaitReady(LONG_READINESS_TIMEOUT) { actuator.healthStatus(E2eConfig.OBSERVED_APP_BASE_URL) shouldBe "UP" }
        awaitReady(LONG_READINESS_TIMEOUT) {
            actuator.healthStatus(E2eConfig.TRAFFIC_GENERATOR_BASE_URL) shouldBe "UP"
        }
        awaitReady(SHORT_READINESS_TIMEOUT) { docker.containerHealthStatus("storefront") shouldBe "healthy" }
        awaitReady(LONG_READINESS_TIMEOUT) {
            docker.containerHealthStatus("browser-traffic-generator") shouldBe "healthy"
        }
        awaitReady(LONG_READINESS_TIMEOUT) {
            assertSoftly {
                docker.containerStateStatus("opensearch-bootstrap") shouldBe "exited"
                docker.containerExitCode("opensearch-bootstrap") shouldBe 0
            }
        }
    }

    private fun awaitReady(timeout: Duration, check: () -> Unit) {
        await.ignoreExceptions() atMost timeout untilAsserted check
    }

    private fun triggerAllScenarios(): String {
        var capturedHappyPathOrderId: String? = null
        for (scenario in allScenarios) {
            val response = trafficGenerator.triggerScenario(scenario)
            response.success shouldBe true
            if (scenario == "HAPPY_PATH") {
                capturedHappyPathOrderId = response.orderId
            }
        }
        val orderId = requireNotNull(capturedHappyPathOrderId) {
            "HAPPY_PATH trigger response did not return an orderId"
        }
        orderId.shouldNotBeBlank()
        return orderId
    }
}
