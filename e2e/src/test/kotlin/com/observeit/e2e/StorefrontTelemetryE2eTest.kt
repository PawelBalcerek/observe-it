package com.observeit.e2e

import com.observeit.e2e.config.E2eConfig
import com.observeit.e2e.fixtures.E2eSuiteHarness
import com.observeit.e2e.fixtures.E2eSuiteHarness.openSearch
import com.observeit.e2e.fixtures.OpenSearchQueries.boolMust
import com.observeit.e2e.fixtures.OpenSearchQueries.boolShould
import com.observeit.e2e.fixtures.OpenSearchQueries.exists
import com.observeit.e2e.fixtures.OpenSearchQueries.term
import io.kotest.assertions.assertSoftly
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
    fun `storefront checkout stitches trace across services, correlates log, and excludes browser-traffic-generator`() {
        // given
        val checkoutSpanQuery = boolMust(
            term("service", Services.STOREFRONT),
            term("name", "storefront.checkout.complete"),
        )
        val browserGeneratorServiceMapQuery = boolShould(
            term("sourceNode.keyAttributes.name", Services.BROWSER_TRAFFIC_GENERATOR),
            term("targetNode.keyAttributes.name", Services.BROWSER_TRAFFIC_GENERATOR),
        )

        // when / then
        await atMost Timeouts.APM untilAsserted {
            openSearch.refresh(Indices.TRACES)
            openSearch.refresh(Indices.LOGS)
            openSearch.refresh(Indices.APM_SPANS)
            openSearch.refresh(Indices.APM_SERVICE_MAP)

            val candidateTraceIds = searchSources(Indices.TRACES, checkoutSpanQuery, size = 20)
                .map { it.path("traceId").asString("") }
                .filter { it.isNotBlank() }
                .distinct()
            candidateTraceIds.shouldNotBeEmpty()

            val stitchedTraceId = candidateTraceIds.firstOrNull { isStitchedCheckoutTrace(it) }.orEmpty()
            val storefrontLogCount = openSearch.count(
                Indices.LOGS,
                boolMust(
                    term("service", Services.STOREFRONT),
                    term("version", E2eConfig.imageTag),
                    term("env", "local"),
                ),
            )
            val correlatedLogCount = if (stitchedTraceId.isNotBlank()) {
                openSearch.count(
                    Indices.LOGS,
                    boolMust(
                        term("traceId", stitchedTraceId),
                        exists("spanId"),
                    ),
                )
            } else {
                0L
            }
            val browserGeneratorSpanCount = openSearch.count(
                Indices.APM_SPANS,
                term("serviceName", Services.BROWSER_TRAFFIC_GENERATOR),
            )
            val browserGeneratorServiceMapCount = openSearch.count(
                Indices.APM_SERVICE_MAP,
                browserGeneratorServiceMapQuery,
            )

            assertSoftly {
                stitchedTraceId.shouldNotBeBlank()
                storefrontLogCount shouldBeGreaterThan 0L
                correlatedLogCount shouldBeGreaterThan 0L
                browserGeneratorSpanCount shouldBe 0L
                browserGeneratorServiceMapCount shouldBe 0L
            }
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

    private fun searchSources(index: String, query: Map<String, Any>, size: Int): List<JsonNode> =
        openSearch.search(index, query = query, size = size)
            .path("hits").path("hits").values()
            .map { it.path("_source") }

    private companion object {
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
            val APM: Duration = Duration.ofSeconds(120)
        }

        @JvmStatic
        @BeforeAll
        fun setUp() {
            E2eSuiteHarness.ensureSmokeScenariosTriggered()
        }
    }
}
