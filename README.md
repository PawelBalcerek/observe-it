# Observe-It

[![CI](https://github.com/PawelBalcerek/observe-it/actions/workflows/ci.yml/badge.svg)](https://github.com/PawelBalcerek/observe-it/actions/workflows/ci.yml)
[![Docs & GitHub Pages](https://github.com/PawelBalcerek/observe-it/actions/workflows/pages.yml/badge.svg)](https://github.com/PawelBalcerek/observe-it/actions/workflows/pages.yml)
[![E2E Verification](https://github.com/PawelBalcerek/observe-it/actions/workflows/e2e.yml/badge.svg)](https://github.com/PawelBalcerek/observe-it/actions/workflows/e2e.yml)
[![Release](https://img.shields.io/github/v/release/PawelBalcerek/observe-it)](https://github.com/PawelBalcerek/observe-it/releases)
[![Documentation](https://img.shields.io/badge/docs-GitHub_Pages-blue)](https://pawelbalcerek.github.io/observe-it/)

Observe-It is an open-source observability reference system and local sandbox for Kotlin/Spring Boot backend
applications and a React browser **Storefront** using OpenTelemetry, OpenSearch, and Prometheus. Rather than a toy
"hello world" or a tutorial that duplicates vendor documentation, it pairs a realistic multi-service system—a browser
**Storefront** (`:3000`) driven by an automated **Browser Traffic Generator** (`:8082`), an **Observed App** processing
customer **Order** workflows, and a continuous **Traffic Generator** driving normal, warning, and failure **Checkout
Scenario** paths across every **Order State**—with OpenTelemetry instrumentation, an **SS4O Log Index**, **SS4O Metrics
Index**, **SS4O Traces Index**, **APM Span Index**, **APM Service Map Index**, **Prometheus Metrics Store**, and the
OpenSearch Dashboards **Observability Workspace**.

Designed for production-minded JVM, Kotlin, Spring Boot, and frontend engineers seeking a realistic full-stack
observability blueprint, as well as developers new to observability who need a guided entry point through multi-service
telemetry, Observe-It distinguishes the core patterns that matter from supporting scaffolding and links directly to
official upstream docs.

## System at a Glance

```mermaid
flowchart LR
  BTG["Browser Traffic Generator (:8082)"] -->|"Playwright Chromium + X-Checkout-Scenario"| SF["Storefront (:3000 / Nginx)"]
  SF -->|"Same-Origin /api/* + traceparent"| OA["Observed App (:8080)"]
  TG["Traffic Generator (:8081)"] -->|"HTTP REST + traceparent + X-Checkout-Scenario"| OA
  OA -->|"MongoDB Wire Protocol"| MDB["MongoDB (:27017)"]
  SF -.->|"Same-Origin /otlp/* -> OTLP HTTP"| OC["OpenTelemetry Collector (:4317, :4318)"]
  TG -.->|"OTLP gRPC (Java Agent)"| OC
  OA -.->|"OTLP gRPC (Java Agent)"| OC
  OC -->|"SS4O Logs, Metrics & Traces"| OS["OpenSearch (:9200)"]
  OC -->|"OTLP HTTP Cumulative Metrics"| PROM["Prometheus (:9090)"]
  OC -->|"OTLP gRPC Trace Fan-Out"| DP["Data Prepper (internal)"]
  DP -->|"APM Spans & Service Map"| OS
  DP -->|"span_derived RED Metrics"| PROM
  OSD["OpenSearch Dashboards (:5601)"] -->|"Observability Workspace & Dashboards"| OS
  OSD -->|"PromQL via OpenSearch SQL"| PROM
```

## 5-Minute Quick Start

### Prerequisites

- **Container Runtime**: Docker with Compose v2 and at least ~5.6 GB available RAM (or scale down
  `browser-traffic-generator` to `0` on memory-constrained laptops).
- **Java Development Kit** *(optional, for local builds)*: JDK 25 (or rely on Gradle toolchain auto-provisioning).

### Quick Start (Pre-Built Images)

Boot the stack directly using pre-built multi-architecture (`linux/amd64` and `linux/arm64`) container images from
GitHub Container Registry (GHCR):

```bash
docker compose up -d
```

### Build from Source & Start

Alternatively, build all four service container images locally (JVM images with the Paketo OpenTelemetry Java Agent
baked in, plus `storefront` and `browser-traffic-generator`) and start the stack:

```bash
make up
```

### Explore Live Telemetry

Once the containers are healthy:

1. Open the **Storefront** at `http://localhost:3000` to browse products, place orders, or visit
   `http://localhost:3000/diagnostics` to trigger slow INP interactions and React Error Boundary crashes on demand.
2. Open OpenSearch Dashboards at `http://localhost:5601` and select the **Observe-It** **Observability Workspace**:
   - Navigate to **Explore → Logs** (`ss4o_logs-*` including `browser.web_vital` events), **Explore → Metrics** (PromQL
     against the **Prometheus Metrics Store** via `observe_it_prometheus`), and **Explore → Traces** (**APM Span Index**
     `otel-v1-apm-span-*` with one-click **Traces → Logs** correlation).
   - Navigate to **APM → Services** and **APM → Application Map** to inspect the dual-entry `storefront` →
     `observed-app` → `mongodb` and `traffic-generator` → `observed-app` → `mongodb` topology and `span_derived` RED
     KPIs.
   - Navigate to **Dashboards** and open **Observe-It Storefront Overview**, **Observe-It Metrics Overview** (including
     **MongoDB Operation Duration (s)**), or **Observe-It Traces Overview** (including **MongoDB Client Span Latency by
     Operation (ms)**) alongside all classic `ss4o_*` saved searches.

> [!TIP]
> To interactively trigger specific **Checkout Scenario** paths on demand or control workload rates, follow the
> [Checkout Scenarios & Dashboards Walkthrough](docs/guides/exploring-telemetry.md).

### Teardown

Stop all containers and purge persisted OpenSearch, MongoDB, and Prometheus data volumes:

```bash
docker compose down -v
```

## How to Navigate This Repository

To help you get the most out of this reference architecture without getting lost in boilerplate, the codebase is
divided into the observability core you should focus on and supporting scaffolding you can safely treat as a black box:

### Start Here — The Observability Core

Focus on these key files and components to understand how OpenTelemetry, MDC correlation, OpenSearch, Prometheus, and
Data Prepper are wired:

- [`docker-compose.yml`](docker-compose.yml) — 11-container network topology, health check dependency chain, memory
  limits (`~5.6 GB` baseline across 10 continuous containers), and OpenTelemetry environment variable configuration.
- [`docker/otel-collector/config.yaml`](docker/otel-collector/config.yaml) — OpenTelemetry Collector `logs`,
  dual-metrics (`metrics/prometheus` + `metrics/opensearch` via `cumulative_to_delta`), and trace fan-out
  (`traces/opensearch` + `traces/dataprepper`) pipelines with `memory_limiter`, `filter/traces`, `filter/metrics`, and
  `batch`.
- [`docker/prometheus/`](docker/prometheus/) — Prometheus `3.16.0` configuration promoting `service.name`,
  `service.version`, and `deployment.environment.name` on OTLP ingestion.
- [`docker/data-prepper/`](docker/data-prepper/) — Traces-only Data Prepper `2.17.1` pipelines (`otel_traces`,
  `otel_apm_service_map` with `dependency_nodes.enabled: true`, and Prometheus remote-write for `span_derived` RED
  metrics).
- [`docker/opensearch-dashboards/`](docker/opensearch-dashboards/) — `observe-it.yml` enabling the OpenSearch
  Dashboards **Observability Workspace**, Explore Logs/Metrics/Traces, and dataset management.
- [`docker/opensearch/`](docker/opensearch/) — OpenSearch bootstrap artifacts: `bootstrap.sh`, SS4O ingest pipelines
  and index templates (`ss4o_logs-*` with `browser.web_vital.*` mappings, `ss4o_metrics-*`, `ss4o_traces-*`),
  `observe_it_prometheus` SQL datasource, `observe-it` workspace + correlations, and `saved-objects.ndjson`.
- [`storefront/src/telemetry/`](storefront/src/telemetry/) & [`storefront/nginx.conf`](storefront/nginx.conf) — OTel JS
  v3 browser tracing (`@opentelemetry/sdk-trace`), browser error & `browser.web_vital` logging
  (`@opentelemetry/sdk-logs`), and the same-origin Nginx reverse proxy (`/api/*` and `/otlp/*`).
- [`build-logic/conventions/src/main/kotlin/conventions/opentelemetry.gradle.kts`](build-logic/conventions/src/main/kotlin/conventions/opentelemetry.gradle.kts)
  — OpenTelemetry convention plugin configuring the Paketo OpenTelemetry buildpack, OpenTelemetry API/testing
  dependencies, and runtime classpath boundary verification.
- [`CorrelationContext`](observed-app/src/main/kotlin/com/observeit/observedapp/correlation/CorrelationContext.kt) &
  [`MdcCorrelationFilter`](observed-app/src/main/kotlin/com/observeit/observedapp/correlation/api/MdcCorrelationFilter.kt)
  — Ingress HTTP filter establishing scoped MDC and active span correlation (`checkout.scenario`, `order.id`,
  `customer.id`).
- [`OrderMdcInterceptor`](observed-app/src/main/kotlin/com/observeit/observedapp/order/api/OrderMdcInterceptor.kt),
  [`OrderTelemetry`](observed-app/src/main/kotlin/com/observeit/observedapp/order/domain/OrderTelemetry.kt),
  [`OrderMetrics`](observed-app/src/main/kotlin/com/observeit/observedapp/order/domain/OrderMetrics.kt),
  [`OtelOrderMetrics`](observed-app/src/main/kotlin/com/observeit/observedapp/order/infrastructure/OtelOrderMetrics.kt),
  [`OrderTracer`](observed-app/src/main/kotlin/com/observeit/observedapp/order/domain/OrderTracer.kt),
  [`OtelOrderTracer`](observed-app/src/main/kotlin/com/observeit/observedapp/order/infrastructure/OtelOrderTracer.kt),
  and [`OrderService`](observed-app/src/main/kotlin/com/observeit/observedapp/order/domain/OrderService.kt) — Domain
  correlation interceptors, SLF4J 2 fluent structured logging, and custom OpenTelemetry domain metrics and traces.

### Safe to Treat as a Black Box — Supporting Scaffolding

These modules support the realistic runtime environment but are secondary to the observability architecture:

- [`observed-app/.../order/`](observed-app/src/main/kotlin/com/observeit/observedapp/order/) — Hexagonal **Order**
  domain, REST endpoints, and
  [`MongoOrderRepository`](observed-app/src/main/kotlin/com/observeit/observedapp/order/infrastructure/MongoOrderRepository.kt)
  persistence modeling the state machine (`CREATED` → `RESERVED` → `PAID` → `SHIPPED` / `FAILED` / `CANCELLED`) to emit
  realistic business and database telemetry.
- [`storefront/src/features/`](storefront/src/features/) — React 19 + Tailwind CSS v4 **Storefront** catalog, cart,
  checkout, order detail, and `/diagnostics` UI pages.
- [`traffic-generator/`](traffic-generator/) — Kotlin/Spring Boot direct-API workload generator driving continuous
  background traffic and weighted **Checkout Scenario** paths to populate OpenSearch automatically.
- [`browser-traffic-generator/`](browser-traffic-generator/) — Uninstrumented Node.js/TypeScript Playwright companion
  driving headless Chromium journeys against the **Storefront** with an interactive `:8082` HTTP control API.
- `build-logic/`, `config/`, `.agents/`, `docs/agents/`, [`AGENTS.md`](AGENTS.md) — Gradle convention plugins,
  Detekt/Ktlint static analysis quality gates, and AI coding-assistant instructions.

## Observability Pillars & Roadmap

Observe-It is developed across six sequential milestones, each adding an observability capability to the shared domain:

| Milestone       | Pillar                                             | Status   | Scope & Capabilities                                                                                                                                                                                                                                                                                                        |
| :-------------- | :------------------------------------------------- | :------- | :-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| **Milestone 1** | Structured Logging                                 | Complete | SLF4J 2 fluent `.addKeyValue()` API, scoped MDC correlation (`checkout.scenario`, `order.id`, `customer.id`), zero-code OpenTelemetry Java Agent log bridge, OpenTelemetry Collector `ss4o` export, OpenSearch `observe-it-logs-pipeline` normalization, and pre-bootstrapped OpenSearch Dashboards saved searches.         |
| **Milestone 2** | Metrics & Dashboards                               | Complete | Auto-instrumented JVM/HTTP metrics, pure `domain` metric ports (`OrderMetrics`, `TrafficMetrics`) over `opentelemetry-api`, 1-second `DELTA` OTLP export, `observe-it-metrics-pipeline` and `observe-it-ss4o-metrics`, `MetricCapture` in-memory tests, and the `Observe-It Metrics Overview` dashboard.                    |
| **Milestone 3** | Distributed Tracing                                | Complete | End-to-end W3C `traceparent` propagation across the **Traffic Generator** and **Observed App**, pure `domain` span ports (`OrderTracer`, `TrafficTracer`), span events and error discipline, `observe-it-traces-pipeline` and `observe-it-ss4o-traces`, `SpanCapture` in-memory tests, and `Observe-It Traces Overview`.    |
| **Milestone 4** | Database Observability & Persistence               | Complete | Hexagonal `MongoOrderRepository` (`MongoTemplate`, BSON `Decimal128`, 1-hour TTL retention), singleton `@ServiceConnection` `MongoDBContainer` integration tests, `OTEL_SEMCONV_STABILITY_OPT_IN=database`, `InstrumentationUtil.suppressInstrumentation`, Collector health-probe filtering, and MongoDB Dashboards panels. |
| **Milestone 5** | Observability Workspace & APM                      | Complete | **Prometheus Metrics Store** (`v3.16.0`), app-side `CUMULATIVE` export + Collector dual-metrics (`cumulative_to_delta`) and trace fan-out, traces-only Data Prepper (**APM Span Index**, **APM Service Map Index**, `span_derived` RED metrics), and OpenSearch Dashboards **Observability Workspace**.                     |
| **Milestone 6** | Frontend Observability & Automated Browser Traffic | Current  | React **Storefront** SPA (`:3000`) behind same-origin Nginx reverse proxy (`/api/*`, `/otlp/*`), OTel JS v3 traces & logs, `browser.web_vital` in **SS4O Log Index**, React Error Boundary + `/diagnostics`, uninstrumented Playwright **Browser Traffic Generator** (`:8082`), and `Observe-It Storefront Overview`.       |

## Documentation & Official Upstream References

### Documentation Site & Narrative Guides

The complete documentation suite is published to the
[Observe-It Documentation Site](https://pawelbalcerek.github.io/observe-it/).
Browse the repository guides and Architecture Decision Records directly:

- [Guides Overview](docs/guides/index.md) — Map of all living narrative and operational guides.
- [Observability Stack & Telemetry Pipeline](docs/guides/observability-stack.md) — Container topology, Paketo
  OpenTelemetry Java Agent buildpack, OpenTelemetry Collector pipeline, and OpenSearch bootstrap.
- [Structured Logging in Kotlin & Spring Boot](docs/guides/structured-logging.md) — SLF4J 2 fluent key-value logging,
  scoped MDC correlation, Logback OTLP bridge, SS4O document normalization, and in-memory unit testing.
- [Metrics & OpenSearch Dashboards in Kotlin & Spring Boot](docs/guides/metrics-and-dashboards.md) — Auto-instrumented
  JVM/HTTP metrics vs. domain metric ports, cardinality boundaries, DELTA temporality, SS4O metrics normalization, and
  `MetricCapture` tests.
- [Distributed Tracing & Cross-Signal Correlation in Kotlin & Spring Boot](docs/guides/distributed-tracing.md) — W3C
  Trace Context propagation, pure domain span ports (`OrderTracer`, `TrafficTracer`), span error discipline, SS4O trace
  normalization, and `SpanCapture` tests.
- [Frontend Observability & Browser Traffic](docs/guides/frontend-observability.md) — Same-origin Nginx reverse proxy
  (`/api/*`, `/otlp/*`), OTel JS v3 traces and logs, `browser.web_vital` in **SS4O Log Index**, React Error Boundary,
  `/diagnostics`, and the uninstrumented **Browser Traffic Generator**.
- [Checkout Scenarios & Dashboards Walkthrough](docs/guides/exploring-telemetry.md) — Checkout Scenario paths,
  **Storefront** (`:3000`), interactive **Traffic Generator** (`:8081`) and **Browser Traffic Generator** (`:8082`)
  APIs, Observability Workspace, and Dashboards investigation workflows.
- [Architecture Decision Records (ADRs)](docs/adr/index.md) — Living index of architectural choices and trade-offs.

### Official Upstream References

Observe-It focuses on how these components integrate in Kotlin and Spring Boot applications, delegating vendor
fundamentals to authoritative upstream manuals:

- [OpenTelemetry Java Zero-Code Instrumentation](https://opentelemetry.io/docs/zero-code/java/agent/) — Java Agent
  configuration, system properties, and supported libraries.
- [OpenTelemetry Collector Documentation](https://opentelemetry.io/docs/collector/) — Receivers, processors
  (`memory_limiter`, `batch`), and exporters.
- [Simple Schema for Observability (SS4O)](https://docs.opensearch.org/latest/observing-your-data/ss4o/) — OpenSearch
  schema conventions for `ss4o_logs-*`, `ss4o_metrics-*`, and `ss4o_traces-*` indices.
- [OpenSearch Dashboards Query Language (DQL)](https://docs.opensearch.org/latest/dashboards/dql/) — Filtering and
  querying structured fields in Discover.
- [SLF4J 2 Fluent Logging API](https://www.slf4j.org/manual.html#fluent) — Structured `.atInfo().addKeyValue(...)`
  logging on the JVM.

## Contributing

Contributions, issues, and discussions are welcome! Please review our project conventions before getting started:

- [Contributing & Git Workflow](CONTRIBUTING.md) — Ticket-driven workflow, branch conventions, and PR lifecycle.
- [Coding Standards](CODING_STANDARDS.md) — Kotlin coding conventions, architecture patterns, and testing guidelines.
