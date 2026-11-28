# Narrative Guides

Observe-It provides living narrative and operational guides explaining both the foundational production patterns of
modern telemetry pipelines and how Observe-It implements them locally using Kotlin, Spring Boot, OpenTelemetry, and
OpenSearch.

Unlike append-only [Architecture Decision Records](../adr/index.md), narrative guides are living documents updated in
place as the codebase evolves so they always reflect the current state of `main`.

## Guide Authoring Structure

Every guide follows a structured 3-step progression:

1. **General Pattern First (Domain-Agnostic)**: Explains the transferable engineering or observability pattern first—the
   problem it solves, how it functions in production architectures, and general rules of thumb.
2. **External Sources & Ecosystem Practice**: Cites authoritative upstream specifications, official manuals, or
   reference architectures demonstrating ecosystem consensus.
3. **In Observe-It**: Walks through Observe-It's concrete reference implementation using the **Order** domain,
   reproducible configuration, and targeted test suites.

## Guides Inventory

| Guide                                                                                              | Pillar                 | Status  | Summary                                                                                                                                                                               |
| :------------------------------------------------------------------------------------------------- | :--------------------- | :------ | :------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| [Observability Stack & Telemetry Pipeline](./observability-stack.md)                               | Telemetry Pipeline     | Current | 11-container topology, Paketo OTel Java Agent, Nginx same-origin proxy, Collector dual-metrics and trace fan-out, Prometheus, Data Prepper, and Observability Workspace bootstrap.    |
| [Structured Logging in Kotlin & Spring Boot](./structured-logging.md)                              | Structured Logging     | Current | SLF4J 2 fluent `.addKeyValue()` API, scoped MDC correlation, Logback OTLP bridge, SS4O document anatomy, and in-memory verification with LogCapture.                                  |
| [Metrics & OpenSearch Dashboards in Kotlin & Spring Boot](./metrics-and-dashboards.md)             | Metrics & Dashboards   | Current | Auto-instrumented JVM/HTTP/DB metrics vs. domain metric ports, cardinality boundaries, CUMULATIVE/DELTA Collector split, Prometheus Metrics Store, SS4O, and MetricCapture tests.     |
| [Distributed Tracing & Cross-Signal Correlation in Kotlin & Spring Boot](./distributed-tracing.md) | Distributed Tracing    | Current | W3C Trace Context propagation, pure domain span ports (OrderTracer, TrafficTracer), MongoDB spans, Collector trace fan-out to Data Prepper & SS4O, and SpanCapture tests.             |
| [Frontend Observability & Browser Traffic](./frontend-observability.md)                            | Frontend Observability | Current | Same-origin Nginx reverse proxy (`/api/*`, `/otlp/*`), OTel JS v3 traces/logs, `browser.web_vital` in SS4O logs, React Error Boundary, `/diagnostics`, and Browser Traffic Generator. |
| [Checkout Scenarios & Dashboards Walkthrough](./exploring-telemetry.md)                            | System & Workload      | Current | Checkout Scenarios, Storefront (`:3000`), Traffic Generator (`:8081`) & Browser Traffic Generator (`:8082`) APIs, Observability Workspace, Storefront Overview, and APM Service Map.  |
