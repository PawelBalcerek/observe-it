package com.observeit.e2e

import com.observeit.e2e.config.E2eConfig
import com.observeit.e2e.fixtures.E2eSuiteHarness.actuator
import com.observeit.e2e.fixtures.E2eSuiteHarness.browserTrafficGenerator
import com.observeit.e2e.fixtures.E2eSuiteHarness.dashboards
import com.observeit.e2e.fixtures.E2eSuiteHarness.docker
import com.observeit.e2e.fixtures.E2eSuiteHarness.ensureStackReady
import com.observeit.e2e.fixtures.E2eSuiteHarness.storefront
import io.kotest.assertions.assertSoftly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

class ContainerAndBootstrapE2eTest {
    @Test
    fun `local and GHCR container images exist for all 4 Observe-It services`() {
        // given
        val expectedImages = listOf(
            "observe-it/observed-app:${E2eConfig.imageTag}",
            "${E2eConfig.imagePrefix}/observed-app:${E2eConfig.imageTag}",
            "observe-it/traffic-generator:${E2eConfig.imageTag}",
            "${E2eConfig.imagePrefix}/traffic-generator:${E2eConfig.imageTag}",
            "observe-it/storefront:${E2eConfig.imageTag}",
            "${E2eConfig.imagePrefix}/storefront:${E2eConfig.imageTag}",
            "observe-it/browser-traffic-generator:${E2eConfig.imageTag}",
            "${E2eConfig.imagePrefix}/browser-traffic-generator:${E2eConfig.imageTag}",
        )

        // when
        val presenceByImage = expectedImages.associateWith { docker.imageExists(it) }

        // then
        assertSoftly {
            presenceByImage.forEach { (image, exists) ->
                exists shouldBe true
                image.isNotBlank() shouldBe true
            }
        }
    }

    @Test
    fun `docker compose containers, bootstrap job, and service endpoints are healthy`() {
        // given
        ensureStackReady()

        // when
        val opensearchHealth = docker.containerHealthStatus("opensearch")
        val mongodbHealth = docker.containerHealthStatus("mongodb")
        val prometheusHealth = docker.containerHealthStatus("prometheus")
        val dataPrepperHealth = docker.containerHealthStatus("data-prepper")
        val dashboardsState = dashboards.overallStatusState()
        val collectorState = docker.containerStateStatus("otel-collector")
        val observedAppHealth = actuator.healthStatus(E2eConfig.OBSERVED_APP_BASE_URL)
        val trafficGeneratorHealth = actuator.healthStatus(E2eConfig.TRAFFIC_GENERATOR_BASE_URL)
        val storefrontContainerHealth = docker.containerHealthStatus("storefront")
        val storefrontHealthz = storefront.healthz()
        val storefrontIndexHtml = storefront.indexHtml()
        val browserTrafficContainerHealth = docker.containerHealthStatus("browser-traffic-generator")
        val browserTrafficHealth = browserTrafficGenerator.healthStatus()
        val bootstrapState = docker.containerStateStatus("opensearch-bootstrap")
        val bootstrapExitCode = docker.containerExitCode("opensearch-bootstrap")

        // then
        assertSoftly {
            opensearchHealth shouldBe "healthy"
            mongodbHealth shouldBe "healthy"
            prometheusHealth shouldBe "healthy"
            dataPrepperHealth shouldBe "healthy"
            dashboardsState shouldBe "green"
            collectorState shouldBe "running"
            observedAppHealth shouldBe "UP"
            trafficGeneratorHealth shouldBe "UP"
            storefrontContainerHealth shouldBe "healthy"
            storefrontHealthz shouldBe "OK"
            storefrontIndexHtml shouldContain "<div id=\"root\">"
            browserTrafficContainerHealth shouldBe "healthy"
            browserTrafficHealth shouldBe "UP"
            bootstrapState shouldBe "exited"
            bootstrapExitCode shouldBe 0
        }
    }

    @Test
    fun `all running continuous containers have zero OOMKilled events`() {
        // given
        ensureStackReady()

        // when
        val oomKilledByContainer = CONTINUOUS_CONTAINERS.associateWith { docker.containerOomKilled(it) }

        // then
        oomKilledByContainer shouldBe CONTINUOUS_CONTAINERS.associateWith { false }
    }

    private companion object {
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
    }
}
