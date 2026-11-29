package com.observeit.e2e

import com.observeit.e2e.config.E2eConfig
import com.observeit.e2e.fixtures.E2eSuiteHarness
import com.observeit.e2e.fixtures.E2eSuiteHarness.openSearch
import com.observeit.e2e.fixtures.E2eSuiteHarness.prometheus
import com.observeit.e2e.fixtures.OpenSearchQueries.boolMust
import com.observeit.e2e.fixtures.OpenSearchQueries.boolShould
import com.observeit.e2e.fixtures.OpenSearchQueries.exists
import com.observeit.e2e.fixtures.OpenSearchQueries.term
import com.observeit.e2e.fixtures.OpenSearchQueries.terms
import com.observeit.e2e.fixtures.PrometheusClientFixture.VectorSample
import io.kotest.assertions.assertSoftly
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotBeBlank
import org.awaitility.kotlin.atMost
import org.awaitility.kotlin.await
import org.awaitility.kotlin.untilAsserted
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.time.Duration

class BackendTelemetryE2eTest {
    @Test
    fun `SS4O Log Index stores normalized logs for both backend services and PAYMENT_GATEWAY_TIMEOUT stacktrace`() {
        // given
        val timeoutErrorQuery = boolMust(
            term("level", "ERROR"),
            term("service", Services.OBSERVED_APP),
            term("attributes.checkout.scenario", "PAYMENT_GATEWAY_TIMEOUT"),
            term("attributes.error.type", "GATEWAY_TIMEOUT"),
            exists("exception"),
        )

        // when / then
        await atMost AWAIT_TIMEOUT untilAsserted {
            openSearch.refresh(Indices.LOGS)
            val observedAppCount = openSearch.count(Indices.LOGS, normalizedServiceQuery(Services.OBSERVED_APP))
            val trafficGenCount = openSearch.count(Indices.LOGS, normalizedServiceQuery(Services.TRAFFIC_GENERATOR))
            val timeoutResponse = openSearch.search(Indices.LOGS, query = timeoutErrorQuery)
            val timeoutHits = timeoutResponse.path("hits").path("total").path("value").asLong(0L)
            val firstException = timeoutResponse.path("hits").path("hits").values().firstOrNull()
                ?.path("_source")?.path("exception")?.asString("")

            assertSoftly {
                observedAppCount shouldBeGreaterThan 0L
                trafficGenCount shouldBeGreaterThan 0L
                timeoutHits shouldBeGreaterThan 0L
                firstException.shouldNotBeBlank()
            }
        }
    }

    @Test
    fun `SS4O Metrics Index stores normalized DELTA metrics for both services without noise`() {
        // given
        val nonDeltaQuery = mapOf(
            "bool" to mapOf(
                "must" to listOf(
                    boolShould(
                        boolMust(term("kind", "SUM"), term("monotonic", true)),
                        term("kind", "HISTOGRAM"),
                    ),
                ),
                "must_not" to listOf(term("aggregationTemporality", "AGGREGATION_TEMPORALITY_DELTA")),
            ),
        )
        val noiseQuery = boolShould(
            boolMust(
                term("name", Metrics.DB_CLIENT_OPERATION_DURATION),
                terms("attributes.db.operation.name", listOf("count", "hello", "isMaster", "listDatabases")),
            ),
            boolMust(
                term("name", "http.server.request.duration"),
                boolShould(
                    term("attributes.http.route", "/actuator/health"),
                    term("attributes.url.path", "/actuator/health"),
                ),
            ),
        )

        // when / then
        await atMost AWAIT_TIMEOUT untilAsserted {
            openSearch.refresh(Indices.METRICS)
            assertSoftly {
                openSearch.count(Indices.METRICS, normalizedServiceQuery(Services.OBSERVED_APP)) shouldBeGreaterThan 0L
                openSearch.count(
                    Indices.METRICS,
                    normalizedServiceQuery(Services.TRAFFIC_GENERATOR),
                ) shouldBeGreaterThan 0L
                openSearch.count(Indices.METRICS, term("name", "orders.created")) shouldBeGreaterThan 0L
                openSearch.count(Indices.METRICS, term("name", "traffic.scenarios.executed")) shouldBeGreaterThan 0L
                openSearch.count(
                    Indices.METRICS,
                    boolMust(
                        term("name", Metrics.DB_CLIENT_OPERATION_DURATION),
                        term("attributes.db.system.name", "mongodb"),
                    ),
                ) shouldBeGreaterThan 0L
                openSearch.count(Indices.METRICS, exists("attributes.data_stream")) shouldBe 0L
                openSearch.count(Indices.METRICS, nonDeltaQuery) shouldBe 0L
                openSearch.count(Indices.METRICS, noiseQuery) shouldBe 0L
            }
        }
    }

    @Test
    fun `SS4O Traces Index stitches HAPPY_PATH across services and MongoDB, correlates logs, and filters noise`() {
        // given
        val orderId = happyPathOrderId
        val noiseQuery = boolShould(
            term("name", "count orders"),
            terms("attributes.db.operation.name", listOf("hello", "isMaster", "listDatabases")),
            term("attributes.http.route", "/actuator/health"),
            term("attributes.url.path", "/actuator/health"),
        )

        // when / then
        await atMost AWAIT_TIMEOUT untilAsserted {
            openSearch.refresh(Indices.TRACES)
            openSearch.refresh(Indices.LOGS)
            val traceId = findHappyPathTraceId(orderId)
            val spans = openSearch.search(Indices.TRACES, query = term("traceId", traceId), size = 100)
                .path("hits").path("hits").values().map { it.path("_source") }
            val services = spans.map { it.path("service").asString("") }.toSet()
            val allSpanIds = spans.map { it.path("spanId").asString("") }.toSet()
            val rootSpans = spans.filter { it.path("parentSpanId").asString("").isEmpty() }
            val childParentIds = spans.map { it.path("parentSpanId").asString("") }.filter { it.isNotEmpty() }

            val logsResponse = openSearch.search(Indices.LOGS, query = term("traceId", traceId), size = 50)
            val logsCount = logsResponse.path("hits").path("total").path("value").asLong(0L)
            val matchedSpanIds = logsResponse.path("hits").path("hits").values()
                .map { it.path("_source").path("spanId").asString("") }
                .count { it.isNotEmpty() && it in allSpanIds }

            assertSoftly {
                services shouldContainAll listOf(Services.TRAFFIC_GENERATOR, Services.OBSERVED_APP)
                rootSpans.size shouldBe 1
                childParentIds.all { it in allSpanIds } shouldBe true
                spans.any {
                    it.path("service").asString("") == Services.TRAFFIC_GENERATOR &&
                        it.path("kind").asString("") in SpanKinds.CLIENT
                } shouldBe true
                spans.any {
                    it.path("service").asString("") == Services.OBSERVED_APP &&
                        it.path("kind").asString("") in SpanKinds.SERVER
                } shouldBe true
                spans.any {
                    it.path("attributes").path("db.system.name").asString("") == "mongodb"
                } shouldBe true
                logsCount shouldBeGreaterThan 0L
                matchedSpanIds.toLong() shouldBeGreaterThan 0L
                openSearch.count(Indices.TRACES, exists("attributes.data_stream")) shouldBe 0L
                openSearch.count(Indices.TRACES, noiseQuery) shouldBe 0L
            }
        }
    }

    @Test
    fun `Prometheus Metrics Store ingests cumulative OTLP metrics with promoted resource labels and filters noise`() {
        // given
        val expectedVersion = E2eConfig.imageTag
        val actuatorRouteNoiseQuery = """http_server_request_duration_seconds_count{http_route="/actuator/health"}"""
        val actuatorPathNoiseQuery = """http_server_request_duration_seconds_count{url_path="/actuator/health"}"""
        val mongoAdminNoiseQuery =
            """db_client_operation_duration_seconds_count{db_operation_name=~"hello|isMaster|listDatabases"}"""

        // when / then
        await atMost AWAIT_TIMEOUT untilAsserted {
            val ordersCreated = prometheus.queryVector("orders_created_total")
            val trafficScenarios = prometheus.queryVector("traffic_scenarios_executed_total")
            val dbClientOperations = prometheus.queryVector("db_client_operation_duration_seconds_count")
            val actuatorRouteNoise = prometheus.queryVector(actuatorRouteNoiseQuery)
            val actuatorPathNoise = prometheus.queryVector(actuatorPathNoiseQuery)
            val mongoAdminNoise = prometheus.queryVector(mongoAdminNoiseQuery)

            assertSoftly {
                ordersCreated.shouldHavePositiveMetric(Services.OBSERVED_APP, expectedVersion)
                trafficScenarios.shouldHavePositiveMetric(Services.TRAFFIC_GENERATOR, expectedVersion)
                dbClientOperations.shouldHavePositiveMetric(Services.OBSERVED_APP, expectedVersion)
                actuatorRouteNoise.shouldBeEmpty()
                actuatorPathNoise.shouldBeEmpty()
                mongoAdminNoise.shouldBeEmpty()
            }
        }
    }

    private fun normalizedServiceQuery(service: String): Map<String, Any> = boolMust(
        term("service", service),
        term("version", E2eConfig.imageTag),
        term("env", "local"),
    )

    private fun findHappyPathTraceId(orderId: String): String {
        val response = openSearch.search(
            Indices.TRACES,
            query = boolMust(
                term("name", "checkout.scenario"),
                term("attributes.checkout.scenario", "HAPPY_PATH"),
                term("attributes.order.id", orderId),
            ),
            size = 5,
        )
        response.path("hits").path("total").path("value").asLong(0L) shouldBe 1L
        return response.path("hits").path("hits").first().path("_source").path("traceId").asString("")
    }

    private fun List<VectorSample>.shouldHavePositiveMetric(expectedService: String, expectedVersion: String) {
        shouldNotBeEmpty()
        sumOf { it.value } shouldBeGreaterThan 0.0
        forEach { sample ->
            sample.labels["service_name"] shouldBe expectedService
            sample.labels["service_version"] shouldBe expectedVersion
            sample.labels["deployment_environment_name"] shouldBe "local"
        }
    }

    private companion object {
        val AWAIT_TIMEOUT: Duration = Duration.ofSeconds(30)

        object Indices {
            const val LOGS = "ss4o_logs-observe-it-local"
            const val METRICS = "ss4o_metrics-observe-it-local"
            const val TRACES = "ss4o_traces-observe-it-local"
        }

        object Services {
            const val OBSERVED_APP = "observed-app"
            const val TRAFFIC_GENERATOR = "traffic-generator"
        }

        object Metrics {
            const val DB_CLIENT_OPERATION_DURATION = "db.client.operation.duration"
        }

        object SpanKinds {
            val CLIENT = setOf("Client", "CLIENT", "SPAN_KIND_CLIENT")
            val SERVER = setOf("Server", "SERVER", "SPAN_KIND_SERVER")
        }

        lateinit var happyPathOrderId: String

        @JvmStatic
        @BeforeAll
        fun setUp() {
            happyPathOrderId = E2eSuiteHarness.happyPathOrderId()
        }
    }
}
