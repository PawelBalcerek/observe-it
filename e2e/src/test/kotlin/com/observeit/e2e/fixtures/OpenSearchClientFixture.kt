package com.observeit.e2e.fixtures

import com.observeit.e2e.config.E2eConfig
import tools.jackson.databind.JsonNode

class OpenSearchClientFixture(
    private val http: HttpJsonClient,
    private val baseUrl: String = E2eConfig.OPENSEARCH_BASE_URL,
) {
    fun queryPromQlRange(
        datasourceName: String,
        promQl: String,
        startEpochSeconds: Long,
        endEpochSeconds: Long,
        step: String = "60s",
    ): List<PromQlSeries> {
        val query = "source = $datasourceName.query_range('$promQl', $startEpochSeconds, $endEpochSeconds, '$step')"
        val response = http.postJson("$baseUrl/_plugins/_ppl", mapOf("query" to query))
        val schemaNames = response.path("schema").values().map { it.path("name").asString("") }
        val labelsIndex = schemaNames.indexOf("@labels")
        val valueIndex = schemaNames.indexOf("@value")
        return response.path("datarows").values().map { row ->
            val labels = row.path(labelsIndex).properties().asSequence()
                .associate { (key, value) -> key to value.asString("") }
            val values = row.path(valueIndex).values().map { it.asDouble(0.0) }
            PromQlSeries(labels = labels, values = values)
        }
    }

    fun refresh(index: String) {
        http.postJson("$baseUrl/$index/_refresh")
    }

    fun count(index: String, query: Map<String, Any>): Long {
        val response = http.postJson("$baseUrl/$index/_count", mapOf("query" to query))
        return response.path("count").asLong(0L)
    }

    fun search(index: String, query: Map<String, Any>, size: Int = 10, aggs: Map<String, Any>? = null): JsonNode {
        val payload = buildMap {
            put("size", size)
            put("query", query)
            if (aggs != null) put("aggs", aggs)
        }
        return http.postJson("$baseUrl/$index/_search", payload)
    }

    fun termsAggregationKeys(
        index: String,
        field: String,
        query: Map<String, Any> = mapOf("match_all" to emptyMap<String, Any>()),
        size: Int = 50,
    ): Set<String> {
        val aggs = mapOf(
            "keys" to mapOf(
                "terms" to mapOf("field" to field, "size" to size),
            ),
        )
        val response = search(index = index, query = query, size = 0, aggs = aggs)
        return response.path("aggregations").path("keys").path("buckets")
            .values()
            .map { it.path("key").asString("") }
            .toSet()
    }

    data class PromQlSeries(val labels: Map<String, String>, val values: List<Double>)
}
