package com.observeit.e2e.fixtures

import com.observeit.e2e.config.E2eConfig

class StorefrontClientFixture(
    private val http: HttpJsonClient,
    private val baseUrl: String = E2eConfig.STOREFRONT_BASE_URL,
) {
    fun healthz(): String = http.getText("$baseUrl/healthz").trim()

    fun indexHtml(): String = http.getText("$baseUrl/")
}
