package com.observeit.e2e.fixtures

import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.jacksonMapperBuilder
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse.BodyHandlers
import java.time.Duration

class HttpJsonClient(
    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(CONNECT_TIMEOUT)
        .build(),
    private val mapper: JsonMapper = jacksonMapperBuilder().build(),
) {
    fun getJson(url: String, headers: Map<String, String> = emptyMap()): JsonNode =
        mapper.readTree(getText(url, headers))

    fun getJsonOrNull(url: String, headers: Map<String, String> = emptyMap()): JsonNode? {
        val builder = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(DEFAULT_REQUEST_TIMEOUT)
            .GET()
        headers.forEach { (key, value) -> builder.header(key, value) }
        val response = httpClient.send(builder.build(), BodyHandlers.ofString())
        if (response.statusCode() == 404) return null
        check(response.statusCode() in 200..299) {
            "HTTP GET $url failed with status ${response.statusCode()}: ${response.body()}"
        }
        return mapper.readTree(response.body())
    }

    fun getText(url: String, headers: Map<String, String> = emptyMap()): String {
        val builder = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(DEFAULT_REQUEST_TIMEOUT)
            .GET()
        headers.forEach { (key, value) -> builder.header(key, value) }
        return execute(builder.build())
    }

    fun postJson(url: String, body: Any? = null, timeout: Duration = DEFAULT_REQUEST_TIMEOUT): JsonNode {
        val publisher = if (body == null) {
            BodyPublishers.noBody()
        } else {
            BodyPublishers.ofString(mapper.writeValueAsString(body))
        }
        val request = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(timeout)
            .header("Content-Type", "application/json")
            .POST(publisher)
            .build()
        return mapper.readTree(execute(request))
    }

    private fun execute(request: HttpRequest): String {
        val response = httpClient.send(request, BodyHandlers.ofString())
        check(response.statusCode() in 200..299) {
            "HTTP ${request.method()} ${request.uri()} failed with status ${response.statusCode()}: ${response.body()}"
        }
        return response.body()
    }

    private companion object {
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(10)
        val DEFAULT_REQUEST_TIMEOUT: Duration = Duration.ofSeconds(30)
    }
}
