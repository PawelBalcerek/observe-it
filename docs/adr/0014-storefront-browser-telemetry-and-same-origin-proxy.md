# 0014. Storefront Browser OpenTelemetry Instrumentation and Same-Origin Reverse Proxy

**Status:** Accepted

## Context

Milestones 1 through 5 established backend observability across the Kotlin/Spring Boot **Observed App**, **Traffic
Generator**, MongoDB, OpenTelemetry Collector, **Prometheus Metrics Store**, traces-only Data Prepper, and the
OpenSearch Dashboards **Observability Workspace**. Adding a browser-based **Storefront** SPA introduces three browser
observability constraints that differ from server-side JVM instrumentation:

1. **Cross-origin OTLP and API exposure**: Exposing `otel-collector:4318` or `observed-app:8080` directly to browser
   tabs requires CORS configuration on both services, triggers `OPTIONS` preflight requests on every OTLP export and
   JSON API call, and forces explicit `propagateTraceHeaderCorsUrls` rules before W3C `traceparent` headers are
   attached to `fetch()` calls.
2. **Browser SDK stability and bundle hygiene**: The OpenTelemetry JavaScript ecosystem includes experimental browser
   wrappers and broad meta-packages (`@opentelemetry/auto-instrumentations-web`) that bundle unused instrumentations,
   whereas focused OTel JS v3 packages allow strict control over context propagation and bundle size.
3. **Browser Core Web Vitals vs. Prometheus cardinality**: Core Web Vitals (`LCP`, `INP`, `CLS`, `FCP`, `TTFB`) are
   ephemeral, per-tab, per-navigation observations carrying high-cardinality URL paths and navigation types. Pushing
   raw browser metrics via `@opentelemetry/sdk-metrics` into the **Prometheus Metrics Store** risks series churn and
   distorted cumulative counters across short-lived tabs, while Data Prepper already derives `storefront` RED metrics
   from browser spans.

## Decision

We instrument the **Storefront** with focused OpenTelemetry JS v3 tracing and logging packages behind a same-origin
Nginx reverse proxy and emit Core Web Vitals as structured log events into the **SS4O Log Index**:

1. **Same-origin reverse proxy (`/api/*` and `/otlp/*`)**:
   [`storefront/nginx.conf`](https://github.com/PawelBalcerek/observe-it/blob/main/storefront/nginx.conf) (served in an
   unprivileged `nginx/nginx-unprivileged` Alpine image) and
   [`storefront/vite.config.ts`](https://github.com/PawelBalcerek/observe-it/blob/main/storefront/vite.config.ts) in
   local development proxy `/api/*` → `http://observed-app:8080` and `/otlp/*` → `http://otel-collector:4318`
   (stripping the `/otlp` prefix). `otel-collector:4318` remains internal to `observe-it-net` with zero CORS headers,
   zero `OPTIONS` preflights, and automatic same-origin W3C `traceparent` stitching from browser `fetch()` to the
   **Observed App**.
2. **OTel JS v3 tracing SDK and targeted instrumentations**:
   [`storefront/src/telemetry/bootstrap.ts`](https://github.com/PawelBalcerek/observe-it/blob/main/storefront/src/telemetry/bootstrap.ts)
   configures `@opentelemetry/sdk-trace` (`TracerProvider`, `BatchSpanProcessor`, `OTLPTraceExporter` →
   `/otlp/v1/traces`), `ZoneContextManager` (extended with an active domain span stack fallback), and
   `CompositePropagator` (`W3CTraceContextPropagator` + `W3CBaggagePropagator`). Resource attributes identify
   `service.name=storefront`, `service.version` (from `VITE_APP_VERSION`), `deployment.environment.name=local`, and
   `@opentelemetry/opentelemetry-browser-detector` metadata. Auto-instrumentation is limited to
   `FetchInstrumentation` (with `ignoreUrls: [/\/otlp\//]`), `DocumentLoadInstrumentation`, and
   `UserInteractionInstrumentation` (`["click", "submit"]`), paired with custom spans (`storefront.checkout.start`,
   `storefront.checkout.complete`) behind [`storefront/src/telemetry/`](https://github.com/PawelBalcerek/observe-it/tree/main/storefront/src/telemetry).
3. **Browser logs, crash capture, and `browser.web_vital` events via `@opentelemetry/sdk-logs`**:
   `LoggerProvider` with `BatchLogRecordProcessor` and `OTLPLogExporter` (`/otlp/v1/logs`) exports structured browser
   errors (`AppErrorBoundary`, `window.error`, `window.unhandledrejection`), checkout failure logs, and `web-vitals`
   callbacks (`LCP`, `CLS`, `INP`, `FCP`, `TTFB`) as `browser.web_vital` log events into the **SS4O Log Index**. Every
   log record carries `severityText`, `body`, and `service.*` / `deployment.environment.name` so
   `observe-it-logs-pipeline` normalizes browser logs identically to backend logs with automatic `traceId` / `spanId`
   correlation. Raw `@opentelemetry/sdk-metrics` export is omitted; `storefront` RED metrics populate the **Prometheus
   Metrics Store** automatically via Data Prepper's `otel_apm_service_map` pipeline.

## Considered Options

1. **Direct browser OTLP export to `otel-collector:4318` with CORS**:
   Direct cross-origin export was rejected because it exposes the Collector port on the host, requires maintaining CORS
   allowlists on both the Collector and **Observed App**, doubles network requests with `OPTIONS` preflights, and
   requires explicit `propagateTraceHeaderCorsUrls` configuration for W3C `traceparent` injection.
2. **Pushing browser Core Web Vitals through `@opentelemetry/sdk-metrics` to Prometheus**:
   Browser-side OTLP metrics export was rejected because ephemeral browser tabs break cumulative counter semantics,
   high-cardinality `url.path` / `navigation_type` attributes risk Prometheus series bloat, and OpenTelemetry browser
   semantic conventions model `browser.web_vital` as event/log records rather than long-lived process metrics.
3. **Bundled `@opentelemetry/auto-instrumentations-web` or experimental `@opentelemetry/browser-sdk`**:
   The meta-package and experimental wrapper were rejected because they pull unused instrumentations into the client
   bundle and obscure the explicit provider, processor, and propagator wiring that Observe-It aims to teach.

## Consequences

- **Good, because** browser-to-backend distributed traces (`storefront` → `observed-app` → `mongodb`) stitch
  automatically with zero CORS configuration and zero `OPTIONS` preflight noise.
- **Good, because** Core Web Vitals, React Error Boundary crashes, and unhandled promise rejections land directly in
  `ss4o_logs-*` through the existing `observe-it-logs-pipeline` with typed `attributes.browser.web_vital.*` fields and
  `traceId` correlation, without inflating Prometheus series cardinality.
- **Good, because** isolating all `@opentelemetry/*` and `web-vitals` imports inside `storefront/src/telemetry/` (enforced
  by Biome lint rules) keeps UI features decoupled from SDK internals and testable with in-memory exporters in Vitest.
- **Bad, because** `pagehide` and `visibilitychange` flushes are best-effort in browsers, so telemetry emitted right
  before an abrupt tab kill can still be dropped.
- **Neutral, because** Nginx adds a lightweight `64m` container in `docker-compose.yml` (`:3000` → `:8080`) that serves
  static assets and reverse-proxies both `/api/*` and `/otlp/*`.
