# Observe-It

An open-source observability reference system demonstrating how to instrument, collect, and explore telemetry from
Kotlin/Spring Boot backend applications and a React browser **Storefront** using OpenTelemetry, OpenSearch, and
Prometheus.

## Language

**Observed App**: The backend application under observation that processes incoming orders and emits telemetry via the
OpenTelemetry Java Agent. _Avoid_: Target app, server, demo service, main app

**Storefront**: The React single-page application (`storefront/`) served behind a same-origin Nginx reverse proxy that
lets shoppers browse products, complete **Order** checkout flows, exercise `/diagnostics`, and emit browser
OpenTelemetry traces, logs, and Core Web Vitals. _Avoid_: Web app, frontend demo, UI client, shop app

**Traffic Generator**: The companion Kotlin/Spring Boot application (`traffic-generator/`) that continuously sends
synthetic HTTP API requests to the Observed App to exercise normal, warning, and failure paths. _Avoid_: Load tester,
benchmark runner, client app, simulator

**Browser Traffic Generator**: The coexisting, uninstrumented Node.js/TypeScript Playwright companion service
(`browser-traffic-generator/`) that drives real headless Chromium journeys against the **Storefront** so browser
telemetry originates cleanly from `storefront`. _Avoid_: Headless bot, UI load tester, synthetic browser runner, e2e
crawler

**Order**: A simulated customer purchase request submitted by the **Storefront** or **Traffic Generator** to the
**Observed App**. _Avoid_: Purchase, transaction, basket

**Order State**: The current lifecycle stage of an Order (`CREATED`, `RESERVED`, `PAID`, `SHIPPED`, `FAILED`, or
`CANCELLED`). _Avoid_: Status, phase, step

**Order Line Item**: A requested product SKU, quantity, and unit price within an Order. _Avoid_: Cart item, product row,
entry

**Checkout Scenario**: A predefined end-to-end behavioral path (such as Happy Path, Low-Stock Warning, or Payment
Gateway Timeout) driven by the **Traffic Generator** or **Browser Traffic Generator** across an Order's lifecycle.
_Avoid_: Test case, simulation script, workload profile

**SS4O Log Index**: The OpenSearch index conforming to the Simple Schema for Observability where structured log records
and `browser.web_vital` events from the **Observed App**, **Traffic Generator**, and **Storefront** are stored and
queried. _Avoid_: Log bucket, log table, ELK index

**SS4O Metrics Index**: The OpenSearch index conforming to the Simple Schema for Observability where OTLP metric data
points from the **Observed App** and **Traffic Generator** are stored and queried. _Avoid_: Metrics bucket, metrics
table, Prometheus store

**SS4O Traces Index**: The OpenSearch index conforming to the Simple Schema for Observability where OTLP trace span
documents from the **Storefront**, **Observed App**, and **Traffic Generator** are stored and queried. _Avoid_: Trace
bucket, span table, Jaeger store

**Prometheus Metrics Store**: The Prometheus time-series store holding cumulative OTLP metrics from the **Observed App**
and **Traffic Generator** alongside span-derived RED metrics for PromQL exploration and APM views. _Avoid_: Metrics
index, TSDB bucket, OpenSearch metrics

**APM Span Index**: The OpenSearch index holding OpenTelemetry trace spans formatted for OpenSearch Dashboards trace
exploration, trace-to-log correlation, and APM drill-downs. _Avoid_: SS4O Traces Index, Jaeger store, raw trace bucket

**APM Service Map Index**: The OpenSearch index storing aggregated service-to-service and dependency edges derived from
trace spans to power the APM Services and Service Map views. _Avoid_: Topology table, dependency cache, trace index

**Observability Workspace**: The OpenSearch Dashboards workspace unifying Logs, Metrics, Traces, cross-signal
correlations, APM Services and Service Map, and classic Dashboards for Observe-It. _Avoid_: Tenant, Kibana space,
classic Discover
