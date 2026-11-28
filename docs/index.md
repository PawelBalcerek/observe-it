# Observe-It Documentation

Observe-It is an open-source observability reference system and local sandbox for Kotlin/Spring Boot backend
applications and a React browser **Storefront** using OpenTelemetry, OpenSearch, and Prometheus. Rather than a toy
"hello world" or a tutorial that duplicates vendor documentation, it pairs a realistic multi-service system—a browser
**Storefront** (`:3000`) driven by an automated **Browser Traffic Generator** (`:8082`), an **Observed App** processing
customer **Order** workflows, and a continuous **Traffic Generator** driving normal, warning, and failure **Checkout
Scenario** paths across every **Order State**—with OpenTelemetry instrumentation, an **SS4O Log Index**, **SS4O Metrics
Index**, **SS4O Traces Index**, **APM Span Index**, **APM Service Map Index**, **Prometheus Metrics Store**, and the
OpenSearch Dashboards **Observability Workspace**.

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

## Quick Start

Prerequisites: JDK 25 (or Gradle toolchain auto-provisioning) and Docker with Compose (~5.6 GB RAM).

Build all four service container images (JVM images with the Paketo OpenTelemetry Java Agent baked in, plus
`storefront` and `browser-traffic-generator`) and start the stack:

```bash
make up
```

Or pull pre-built images and start the stack directly:

```bash
docker compose up -d
```

Once all containers are healthy, open the **Storefront** at `http://localhost:3000` (including `/diagnostics` for
on-demand slow INP and React Error Boundary triggers) and open OpenSearch Dashboards at `http://localhost:5601`,
selecting the `Observe-It` **Observability Workspace** to explore live logs and Core Web Vitals (**Explore → Logs** on
`ss4o_logs-*`), run PromQL queries (**Explore → Metrics** against the **Prometheus Metrics Store**), inspect span
waterfalls with one-click **Traces → Logs** correlation (**Explore → Traces** on `otel-v1-apm-span-*`), view **APM →
Services** and **Application Map** (`storefront` → `observed-app` → `mongodb` alongside `traffic-generator` →
`observed-app` → `mongodb`), or open **Dashboards** → `Observe-It Storefront Overview`, `Observe-It Metrics Overview`,
and `Observe-It Traces Overview`. For a step-by-step walkthrough on triggering scenarios and exploring telemetry, follow
the [Checkout Scenarios & Dashboards Walkthrough](./guides/exploring-telemetry.md).

To stop the stack and remove volumes:

```bash
make reset
```

## Guided Reading Path

### Narrative Guides

Explore living narrative and operational guides in the [Guides Overview](./guides/index.md):

- [Observability Stack & Telemetry Pipeline](./guides/observability-stack.md) — Container topology, Paketo
  OpenTelemetry Java Agent buildpack, OpenTelemetry Collector pipeline, and OpenSearch bootstrap.
- [Structured Logging in Kotlin & Spring Boot](./guides/structured-logging.md) — SLF4J 2 fluent key-value logging,
  scoped MDC correlation, Logback OTLP bridge, SS4O document normalization, and in-memory unit testing.
- [Metrics & OpenSearch Dashboards in Kotlin & Spring Boot](./guides/metrics-and-dashboards.md) — Auto-instrumented
  JVM/HTTP metrics vs. domain metric ports, cardinality boundaries, DELTA temporality, SS4O metrics normalization, and
  `MetricCapture` tests.
- [Distributed Tracing & Cross-Signal Correlation in Kotlin & Spring Boot](./guides/distributed-tracing.md) — W3C Trace
  Context propagation, pure domain span ports (`OrderTracer`, `TrafficTracer`), span error discipline, SS4O trace
  normalization, and `SpanCapture` tests.
- [Frontend Observability & Browser Traffic](./guides/frontend-observability.md) — Same-origin Nginx reverse proxy
  (`/api/*` + `/otlp/*`), OTel JS v3 browser traces and logs, `browser.web_vital` events in SS4O logs, React Error
  Boundary crash logging, `/diagnostics`, and the uninstrumented **Browser Traffic Generator**.
- [Checkout Scenarios & Dashboards Walkthrough](./guides/exploring-telemetry.md) — Checkout Scenario paths, Storefront
  (`:3000`), interactive **Traffic Generator** (`:8081`) and **Browser Traffic Generator** (`:8082`) APIs,
  Observability Workspace, and Dashboards investigation workflows.

### Architecture Decision Records

Architecture Decision Records (ADRs) capture point-in-time, append-only architectural choices and their rationale,
trade-offs, and consequences. See the [ADR Index](./adr/index.md) for more.

## Observability Pillars & Roadmap

| Milestone       | Pillar                                             | Status   | Scope & Capabilities                                                                                                                                                                                                                                                                                                        |
| :-------------- | :------------------------------------------------- | :------- | :-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| **Milestone 1** | Structured Logging                                 | Complete | SLF4J 2 fluent `.addKeyValue()` API, scoped MDC correlation (`checkout.scenario`, `order.id`, `customer.id`), zero-code OpenTelemetry Java Agent log bridge, OpenTelemetry Collector `ss4o` export, OpenSearch `observe-it-logs-pipeline` normalization, and pre-bootstrapped OpenSearch Dashboards saved searches.         |
| **Milestone 2** | Metrics & Dashboards                               | Complete | Auto-instrumented JVM/HTTP metrics, pure `domain` metric ports (`OrderMetrics`, `TrafficMetrics`) over `opentelemetry-api`, 1-second `DELTA` OTLP export, `observe-it-metrics-pipeline` and `observe-it-ss4o-metrics`, `MetricCapture` in-memory tests, and the `Observe-It Metrics Overview` dashboard.                    |
| **Milestone 3** | Distributed Tracing                                | Complete | End-to-end W3C `traceparent` propagation across the **Traffic Generator** and **Observed App**, pure `domain` span ports (`OrderTracer`, `TrafficTracer`), span events and error discipline, `observe-it-traces-pipeline` and `observe-it-ss4o-traces`, `SpanCapture` in-memory tests, and `Observe-It Traces Overview`.    |
| **Milestone 4** | Database Observability & Persistence               | Complete | Hexagonal `MongoOrderRepository` (`MongoTemplate`, BSON `Decimal128`, 1-hour TTL retention), singleton `@ServiceConnection` `MongoDBContainer` integration tests, `OTEL_SEMCONV_STABILITY_OPT_IN=database`, `InstrumentationUtil.suppressInstrumentation`, Collector health-probe filtering, and MongoDB Dashboards panels. |
| **Milestone 5** | Observability Workspace & APM                      | Complete | **Prometheus Metrics Store** (`v3.16.0`), app-side `CUMULATIVE` export + Collector dual-metrics (`cumulative_to_delta`) and trace fan-out, traces-only Data Prepper (**APM Span Index**, **APM Service Map Index**, `span_derived` RED metrics), and OpenSearch Dashboards **Observability Workspace**.                     |
| **Milestone 6** | Frontend Observability & Automated Browser Traffic | Current  | React **Storefront** SPA (`:3000`) behind same-origin Nginx reverse proxy (`/api/*`, `/otlp/*`), OTel JS v3 traces & logs, `browser.web_vital` in **SS4O Log Index**, React Error Boundary + `/diagnostics`, uninstrumented Playwright **Browser Traffic Generator** (`:8082`), and `Observe-It Storefront Overview`.       |

## Official Upstream References

Observe-It focuses on how these tools fit together in a production-style Kotlin/Spring Boot system, delegating vendor
fundamentals to canonical upstream documentation alongside core repository entry points:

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
- [Observe-It Repository README](https://github.com/PawelBalcerek/observe-it/blob/main/README.md) — Self-contained
  repository front door, 5-minute Quick Start, and codebase navigation map.
- [Contributing & Git Workflow](https://github.com/PawelBalcerek/observe-it/blob/main/CONTRIBUTING.md) — Issue-first
  workflow, branch conventions, and quality gates.
