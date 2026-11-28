package com.observeit.e2e

import com.observeit.e2e.config.E2eConfig
import com.observeit.e2e.fixtures.E2eSuiteHarness.browserTrafficGenerator
import com.observeit.e2e.fixtures.E2eSuiteHarness.ensureStackReady
import com.observeit.e2e.fixtures.E2eSuiteHarness.openSearch
import com.observeit.e2e.fixtures.E2eSuiteHarness.prometheus
import io.kotest.assertions.assertSoftly
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotBeBlank
import org.awaitility.kotlin.atMost
import org.awaitility.kotlin.await
import org.awaitility.kotlin.untilAsserted
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import java.time.Duration

class StorefrontTelemetryE2eTest {
    @Test
    fun `storefront checkout stitches distributed trace across storefront, observed-app, and mongodb`() {
        // given
        val checkoutSpanQuery = boolMust(
            term("service", Services.STOREFRONT),
            term("name", "storefront.checkout.complete"),
        )

        // when / then
        await atMost Timeouts.APM untilAsserted {
            openSearch.refresh(Indices.TRACES)
            openSearch.refresh(Indices.APM_SPANS)

            val candidateTraceIds = searchSources(Indices.TRACES, checkoutSpanQuery, size = 20)
                .map { it.path("traceId").asString("") }
                .filter { it.isNotBlank() }
                .distinct()
            candidateTraceIds.shouldNotBeEmpty()

            val stitchedTraceId = candidateTraceIds.firstOrNull { isStitchedCheckoutTrace(it) }
            stitchedTraceId.orEmpty().shouldNotBeBlank()
        }
    }

    @Test
    fun `APM service map captures storefront to observed-app edge and Prometheus ingests span_derived RED metrics`() {
        // given
        val serviceEdgeQuery = boolMust(
            term("sourceNode.keyAttributes.name", Services.STOREFRONT),
            term("sourceNode.groupByAttributes.telemetry.sdk.language", "webjs"),
            term("targetNode.keyAttributes.name", Services.OBSERVED_APP),
        )

        // when / then
        await atMost Timeouts.APM untilAsserted {
            openSearch.refresh(Indices.APM_SERVICE_MAP)
            val serviceEdgeCount = openSearch.count(Indices.APM_SERVICE_MAP, serviceEdgeQuery)
            val requests = prometheus.queryVector("""request{namespace="span_derived",service="observed-app"}""")
            val errors = prometheus.queryVector("""error{namespace="span_derived",service="observed-app"}""")
            val faults = prometheus.queryVector("""fault{namespace="span_derived",service="observed-app"}""")
            val latencyBuckets = prometheus.queryVector(
                """latency_seconds_bucket{namespace="span_derived",service="observed-app"}""",
            )

            assertSoftly {
                serviceEdgeCount shouldBeGreaterThan 0L
                requests.shouldNotBeEmpty()
                errors.shouldNotBeEmpty()
                faults.shouldNotBeEmpty()
                latencyBuckets.shouldNotBeEmpty()
            }
        }
    }

    @Test
    fun `SS4O log index records storefront web vitals, Error Boundary crash, and correlated workflow logs`() {
        // given
        val webVitalsQuery = boolMust(
            term("service", Services.STOREFRONT),
            term("logger", "storefront.web_vitals"),
        )
        val renderErrorQuery = boolMust(
            term("service", Services.STOREFRONT),
            term("level", "ERROR"),
            term("logger", "storefront.errors"),
            term("attributes.error.source", "react.error_boundary"),
            exists("exception"),
        )
        val workflowLogQuery = boolMust(
            term("service", Services.STOREFRONT),
            term("logger", "storefront.checkout"),
            exists("traceId"),
            exists("spanId"),
            exists("attributes.order.id"),
        )

        // when / then
        await atMost Timeouts.DEFAULT untilAsserted {
            openSearch.refresh(Indices.LOGS)
            openSearch.refresh(Indices.TRACES)

            val webVitalNames = openSearch.termsAggregationKeys(
                Indices.LOGS,
                field = "attributes.browser.web_vital.name",
                query = webVitalsQuery,
            )
            val renderErrorCount = openSearch.count(Indices.LOGS, renderErrorQuery)
            val workflowTraceIds = searchSources(Indices.LOGS, workflowLogQuery, size = 20)
                .map { it.path("traceId").asString("") }
                .filter { it.isNotBlank() }
                .distinct()
            val correlatedWorkflowTraceId = workflowTraceIds.firstOrNull {
                countStorefrontSpansForTrace(it) > 0L
            }

            assertSoftly {
                webVitalNames shouldContainAll EXPECTED_WEB_VITALS
                renderErrorCount shouldBeGreaterThan 0L
                workflowTraceIds.shouldNotBeEmpty()
                correlatedWorkflowTraceId.orEmpty().shouldNotBeBlank()
            }
        }
    }

    @Test
    fun `browser-traffic-generator never appears in APM span index or APM service map`() {
        // given
        val serviceMapQuery = mapOf(
            "bool" to mapOf(
                "should" to listOf(
                    term("sourceNode.keyAttributes.name", Services.BROWSER_TRAFFIC_GENERATOR),
                    term("targetNode.keyAttributes.name", Services.BROWSER_TRAFFIC_GENERATOR),
                ),
                "minimum_should_match" to 1,
            ),
        )

        // when
        openSearch.refresh(Indices.APM_SPANS)
        openSearch.refresh(Indices.APM_SERVICE_MAP)
        val apmSpanCount = openSearch.count(
            Indices.APM_SPANS,
            term("serviceName", Services.BROWSER_TRAFFIC_GENERATOR),
        )
        val serviceMapCount = openSearch.count(Indices.APM_SERVICE_MAP, serviceMapQuery)

        // then
        assertSoftly {
            apmSpanCount shouldBe 0L
            serviceMapCount shouldBe 0L
        }
    }

    private fun isStitchedCheckoutTrace(traceId: String): Boolean {
        val ss4oSpans = searchSources(Indices.TRACES, term("traceId", traceId), size = 100)
        if (!hasStorefrontCheckoutSpans(ss4oSpans) || !hasBackendSpans(ss4oSpans)) {
            return false
        }
        val apmServices = openSearch.termsAggregationKeys(
            Indices.APM_SPANS,
            field = "serviceName",
            query = term("traceId", traceId),
        )
        return apmServices.containsAll(listOf(Services.STOREFRONT, Services.OBSERVED_APP))
    }

    private fun hasStorefrontCheckoutSpans(spans: List<JsonNode>): Boolean {
        val hasClientSpan = spans.any { span ->
            span.path("service").asString("") == Services.STOREFRONT &&
                span.path("kind").asString("") in SpanKinds.CLIENT &&
                span.path("version").asString("") == E2eConfig.imageTag
        }
        val hasCheckoutSpan = spans.any { span ->
            span.path("service").asString("") == Services.STOREFRONT &&
                span.path("name").asString("").startsWith("storefront.checkout.") &&
                span.path("version").asString("") == E2eConfig.imageTag &&
                span.path("resource").path("browser.language").asString("").isNotBlank()
        }
        return hasClientSpan && hasCheckoutSpan
    }

    private fun hasBackendSpans(spans: List<JsonNode>): Boolean {
        val hasObservedAppServer = spans.any { span ->
            span.path("service").asString("") == Services.OBSERVED_APP &&
                span.path("kind").asString("") in SpanKinds.SERVER
        }
        val hasMongoSpan = spans.any { span ->
            span.path("attributes").path("db.system.name").asString("") == "mongodb"
        }
        return hasObservedAppServer && hasMongoSpan
    }

    private fun countStorefrontSpansForTrace(traceId: String): Long = openSearch.count(
        Indices.TRACES,
        boolMust(term("traceId", traceId), term("service", Services.STOREFRONT)),
    )

    private fun searchSources(index: String, query: Map<String, Any>, size: Int): List<JsonNode> =
        openSearch.search(index, query = query, size = size)
            .path("hits").path("hits").values()
            .map { it.path("_source") }

    private fun boolMust(vararg clauses: Map<String, Any>): Map<String, Any> =
        mapOf("bool" to mapOf("must" to clauses.toList()))

    private fun term(field: String, value: Any): Map<String, Any> = mapOf("term" to mapOf(field to value))

    private fun exists(field: String): Map<String, Any> = mapOf("exists" to mapOf("field" to field))

    private companion object {
        val EXPECTED_WEB_VITALS = listOf("LCP", "CLS", "INP", "FCP", "TTFB")

        object Indices {
            const val TRACES = "ss4o_traces-observe-it-local"
            const val LOGS = "ss4o_logs-observe-it-local"
            const val APM_SPANS = "otel-v1-apm-span-*"
            const val APM_SERVICE_MAP = "otel-v2-apm-service-map*"
        }

        object Services {
            const val STOREFRONT = "storefront"
            const val OBSERVED_APP = "observed-app"
            const val BROWSER_TRAFFIC_GENERATOR = "browser-traffic-generator"
        }

        object SpanKinds {
            val CLIENT = setOf("Client", "CLIENT", "SPAN_KIND_CLIENT")
            val SERVER = setOf("Server", "SERVER", "SPAN_KIND_SERVER")
        }

        object Timeouts {
            val DEFAULT: Duration = Duration.ofSeconds(30)
            val APM: Duration = Duration.ofSeconds(120)
        }

        @JvmStatic
        @BeforeAll
        fun setUp() {
            ensureStackReady()
            for (scenario in listOf("HAPPY_PATH", "PAYMENT_DECLINED", "BROWSER_DIAGNOSTICS")) {
                val outcome = browserTrafficGenerator.triggerScenario(scenario)
                outcome.status shouldBe "SUCCESS"
            }
        }
    }
}
