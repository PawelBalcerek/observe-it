package com.observeit.e2e

import com.observeit.e2e.fixtures.E2eSuiteHarness
import com.observeit.e2e.fixtures.E2eSuiteHarness.openSearch
import com.observeit.e2e.fixtures.E2eSuiteHarness.prometheus
import com.observeit.e2e.fixtures.OpenSearchQueries.boolMust
import com.observeit.e2e.fixtures.OpenSearchQueries.exists
import com.observeit.e2e.fixtures.OpenSearchQueries.term
import com.observeit.e2e.fixtures.PrometheusClientFixture.VectorSample
import io.kotest.assertions.assertSoftly
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.string.shouldNotBeBlank
import org.awaitility.kotlin.atMost
import org.awaitility.kotlin.await
import org.awaitility.kotlin.untilAsserted
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.time.Duration

class ApmAndServiceMapE2eTest {
    @Test
    fun `APM Span Index has spans for both backend services, joins HAPPY_PATH with logs, and records timeout error`() {
        // given
        val orderId = happyPathOrderId

        // when / then
        await atMost APM_AWAIT_TIMEOUT untilAsserted {
            openSearch.refresh(APM_SPAN_INDEX)
            openSearch.refresh(LOGS_INDEX)
            val observedAppCount = openSearch.count(APM_SPAN_INDEX, term("serviceName", OBSERVED_APP))
            val trafficGenCount = openSearch.count(APM_SPAN_INDEX, term("serviceName", TRAFFIC_GENERATOR))
            val happyPathTraceId = findTraceIdInLogs(
                boolMust(
                    term("attributes.checkout.scenario", "HAPPY_PATH"),
                    term("attributes.order.id", orderId),
                    exists("traceId"),
                ),
            )
            val joinedSpanServices = openSearch.termsAggregationKeys(
                APM_SPAN_INDEX,
                field = "serviceName",
                query = term("traceId", happyPathTraceId),
            )
            val timeoutErrorSpans = openSearch.count(
                APM_SPAN_INDEX,
                boolMust(
                    term("serviceName", OBSERVED_APP),
                    term("attributes.checkout.scenario", "PAYMENT_GATEWAY_TIMEOUT"),
                    term("attributes.error.type", "GATEWAY_TIMEOUT"),
                    term("status.code", OTEL_ERROR_STATUS_CODE),
                ),
            )

            assertSoftly {
                observedAppCount shouldBeGreaterThan 0L
                trafficGenCount shouldBeGreaterThan 0L
                happyPathTraceId.shouldNotBeBlank()
                joinedSpanServices shouldContainAll listOf(OBSERVED_APP, TRAFFIC_GENERATOR)
                timeoutErrorSpans shouldBeGreaterThan 0L
            }
        }
    }

    @Test
    fun `APM Service Map edges and Prometheus span_derived RED metrics are recorded with zero randomKey noise`() {
        // given
        val expectedServices = listOf(OBSERVED_APP, TRAFFIC_GENERATOR)
        val backendEdgeQuery = boolMust(
            term("sourceNode.keyAttributes.name", TRAFFIC_GENERATOR),
            term("targetNode.keyAttributes.name", OBSERVED_APP),
        )
        val mongodbDependencyQuery = boolMust(
            term("sourceNode.keyAttributes.name", OBSERVED_APP),
            term("targetNode.type", "database"),
            term("targetNode.keyAttributes.name", "mongodb:mongodb"),
            term("targetNode.dependencyAttributes.db.system.name.keyword", "mongodb"),
        )
        val storefrontEdgeQuery = boolMust(
            term("sourceNode.keyAttributes.name", STOREFRONT),
            term("sourceNode.groupByAttributes.telemetry.sdk.language", "webjs"),
            term("targetNode.keyAttributes.name", OBSERVED_APP),
        )

        // when / then
        await atMost APM_AWAIT_TIMEOUT untilAsserted {
            openSearch.refresh(APM_SERVICE_MAP_INDEX)
            val backendEdgeCount = openSearch.count(APM_SERVICE_MAP_INDEX, backendEdgeQuery)
            val mongodbDependencyCount = openSearch.count(APM_SERVICE_MAP_INDEX, mongodbDependencyQuery)
            val storefrontEdgeCount = openSearch.count(APM_SERVICE_MAP_INDEX, storefrontEdgeQuery)
            val requests = prometheus.queryVector("""request{namespace="span_derived"}""")
            val faults = prometheus.queryVector("""fault{namespace="span_derived"}""")
            val faultsOverWindow = prometheus.queryVector("""sum_over_time(fault{namespace="span_derived"}[15m])""")
            val latencyBuckets = prometheus.queryVector("""latency_seconds_bucket{namespace="span_derived"}""")
            val randomKeySeries = prometheus.queryVector("""{namespace="span_derived", randomKey!=""}""")

            assertSoftly {
                backendEdgeCount shouldBeGreaterThan 0L
                mongodbDependencyCount shouldBeGreaterThan 0L
                storefrontEdgeCount shouldBeGreaterThan 0L
                requests.shouldCoverServices(expectedServices)
                faults.shouldCoverServices(expectedServices)
                faultsOverWindow.sumOf { it.value } shouldBeGreaterThan 0.0
                latencyBuckets.shouldCoverServices(expectedServices)
                randomKeySeries.shouldBeEmpty()
            }
        }
    }

    private fun List<VectorSample>.shouldCoverServices(expectedServices: List<String>) {
        shouldNotBeEmpty()
        mapNotNull { it.labels["service"] }.toSet() shouldContainAll expectedServices
    }

    private fun findTraceIdInLogs(query: Map<String, Any>): String {
        val response = openSearch.search(LOGS_INDEX, query = query, size = 1)
        return response.path("hits").path("hits").values().firstOrNull()
            ?.path("_source")?.path("traceId")?.asString("")
            .orEmpty()
    }

    private companion object {
        const val APM_SPAN_INDEX = "otel-v1-apm-span-*"
        const val APM_SERVICE_MAP_INDEX = "otel-v2-apm-service-map*"
        const val LOGS_INDEX = "ss4o_logs-observe-it-local"
        const val OBSERVED_APP = "observed-app"
        const val TRAFFIC_GENERATOR = "traffic-generator"
        const val STOREFRONT = "storefront"
        const val OTEL_ERROR_STATUS_CODE = 2
        val APM_AWAIT_TIMEOUT: Duration = Duration.ofSeconds(120)

        lateinit var happyPathOrderId: String

        @JvmStatic
        @BeforeAll
        fun setUp() {
            happyPathOrderId = E2eSuiteHarness.happyPathOrderId()
        }
    }
}
