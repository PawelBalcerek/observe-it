package com.observeit.e2e

import com.observeit.e2e.config.E2eConfig
import com.observeit.e2e.fixtures.E2eSuiteHarness
import com.observeit.e2e.fixtures.E2eSuiteHarness.actuator
import com.observeit.e2e.fixtures.E2eSuiteHarness.browserTrafficGenerator
import com.observeit.e2e.fixtures.E2eSuiteHarness.dashboards
import com.observeit.e2e.fixtures.E2eSuiteHarness.docker
import com.observeit.e2e.fixtures.E2eSuiteHarness.openSearch
import com.observeit.e2e.fixtures.E2eSuiteHarness.storefront
import io.kotest.assertions.assertSoftly
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.awaitility.kotlin.atMost
import org.awaitility.kotlin.await
import org.awaitility.kotlin.untilAsserted
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

class StackAndWorkspaceE2eTest {
    @Test
    fun `docker compose containers, bootstrap job, Storefront HTTP, and memory limits are healthy`() {
        // given
        val continuousContainers = CONTINUOUS_CONTAINERS

        // when
        val opensearchHealth = docker.containerHealthStatus("opensearch")
        val mongodbHealth = docker.containerHealthStatus("mongodb")
        val prometheusHealth = docker.containerHealthStatus("prometheus")
        val dataPrepperHealth = docker.containerHealthStatus("data-prepper")
        val dashboardsState = dashboards.overallStatusState()
        val collectorState = docker.containerStateStatus("otel-collector")
        val observedAppContainerHealth = docker.containerHealthStatus("observed-app")
        val observedAppHealth = actuator.healthStatus(E2eConfig.OBSERVED_APP_BASE_URL)
        val trafficGeneratorContainerHealth = docker.containerHealthStatus("traffic-generator")
        val trafficGeneratorHealth = actuator.healthStatus(E2eConfig.TRAFFIC_GENERATOR_BASE_URL)
        val storefrontContainerHealth = docker.containerHealthStatus("storefront")
        val storefrontHealthz = storefront.healthz()
        val storefrontIndexHtml = storefront.indexHtml()
        val browserTrafficContainerHealth = docker.containerHealthStatus("browser-traffic-generator")
        val browserTrafficHealth = browserTrafficGenerator.healthStatus()
        val bootstrapState = docker.containerStateStatus("opensearch-bootstrap")
        val bootstrapExitCode = docker.containerExitCode("opensearch-bootstrap")
        val oomKilledByContainer = continuousContainers.associateWith { docker.containerOomKilled(it) }

        // then
        assertSoftly {
            opensearchHealth shouldBe "healthy"
            mongodbHealth shouldBe "healthy"
            prometheusHealth shouldBe "healthy"
            dataPrepperHealth shouldBe "healthy"
            dashboardsState shouldBe "green"
            collectorState shouldBe "running"
            observedAppContainerHealth shouldBe "healthy"
            observedAppHealth shouldBe "UP"
            trafficGeneratorContainerHealth shouldBe "healthy"
            trafficGeneratorHealth shouldBe "UP"
            storefrontContainerHealth shouldBe "healthy"
            storefrontHealthz shouldBe "OK"
            storefrontIndexHtml shouldContain "<div id=\"root\">"
            browserTrafficContainerHealth shouldBe "healthy"
            browserTrafficHealth shouldBe "UP"
            bootstrapState shouldBe "exited"
            bootstrapExitCode shouldBe 0
            oomKilledByContainer shouldBe continuousContainers.associateWith { false }
        }
    }

    @Test
    fun `Observability Workspace is provisioned with core dataset, dashboard, and correlation objects`() {
        // given
        val expectedCoreObjects = listOf(
            "index-pattern:ss4o_logs",
            "index-pattern:ss4o_metrics",
            "index-pattern:ss4o_traces",
            "index-pattern:otel-v1-apm-span",
            "index-pattern:otel-v2-apm-service-map",
            "dashboard:observe-it-metrics-overview",
            "dashboard:observe-it-traces-overview",
            "dashboard:observe-it-storefront-overview",
            "data-connection:observe-it-prometheus",
            "correlations:trace-to-logs-otel-v1-apm-span",
            "correlations:apm-config-observe-it",
        )

        // when
        val workspaceResponse = dashboards.getWorkspace(WORKSPACE_ID)
        val workspaceResult = workspaceResponse.path("result")
        val features = workspaceResult.path("features").values().map { it.asString("") }
        val actualSavedObjects = dashboards.findSavedObjects(
            workspaceId = WORKSPACE_ID,
            types = listOf("index-pattern", "dashboard", "data-connection", "correlations"),
        )

        // then
        assertSoftly {
            workspaceResponse.path("success").asBoolean(false) shouldBe true
            workspaceResult.path("id").asString("") shouldBe WORKSPACE_ID
            workspaceResult.path("name").asString("") shouldBe "Observe-It"
            features shouldContain "use-case-observability"
            actualSavedObjects shouldContainAll expectedCoreObjects
        }
    }

    @Test
    fun `OpenSearch executes live PromQL pass-through query against observe_it_prometheus`() {
        // given
        val metricName = "orders_created_total"

        // when / then
        await atMost AWAIT_TIMEOUT untilAsserted {
            val nowEpochSeconds = Instant.now().epochSecond
            val startEpochSeconds = nowEpochSeconds - 300
            val series = openSearch.queryPromQlRange(
                datasourceName = PROMETHEUS_DATASOURCE,
                promQl = metricName,
                startEpochSeconds = startEpochSeconds,
                endEpochSeconds = nowEpochSeconds,
            )
            val services = series.mapNotNull { it.labels["service_name"] }
            val maxMetricValue = series.flatMap { it.values }.maxOrNull() ?: 0.0

            assertSoftly {
                series.shouldNotBeEmpty()
                services shouldContain "observed-app"
                maxMetricValue shouldBeGreaterThan 0.0
            }
        }
    }

    private companion object {
        const val WORKSPACE_ID = "observe-it"
        const val PROMETHEUS_DATASOURCE = "observe_it_prometheus"
        val AWAIT_TIMEOUT: Duration = Duration.ofSeconds(30)
        val CONTINUOUS_CONTAINERS = listOf(
            "opensearch",
            "opensearch-dashboards",
            "prometheus",
            "data-prepper",
            "otel-collector",
            "mongodb",
            "observed-app",
            "traffic-generator",
            "storefront",
            "browser-traffic-generator",
        )

        @JvmStatic
        @BeforeAll
        fun setUp() {
            E2eSuiteHarness.ensureSmokeScenariosTriggered()
        }
    }
}
