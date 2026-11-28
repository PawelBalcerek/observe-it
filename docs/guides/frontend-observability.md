# Frontend Observability & Browser Traffic

## Same-Origin Reverse Proxy & Zero-CORS Browser Trace Stitching

Connecting browser telemetry to backend distributed traces introduces cross-origin constraints that server-to-server
services never face. When a Single-Page Application (SPA) served from one origin sends API requests to a separate
backend origin and exports OpenTelemetry Protocol (OTLP) payloads to a third collector origin, browsers enforce
Cross-Origin Resource Sharing (CORS) checks on every request. That topology requires maintaining CORS allowlists on
both the backend API and the telemetry collector, doubles network traffic with `OPTIONS` preflight requests, exposes
internal collector ports on the host network, and blocks W3C `traceparent` header injection unless every cross-origin
URL pattern is explicitly allowlisted in the browser fetch instrumentation.

Serving the SPA behind a same-origin reverse proxy eliminates these friction points in a single layer:

```mermaid
flowchart LR
  BR["Browser Tab (SPA)"] -->|"GET / (HTML, JS, CSS)"| RP["Same-Origin Reverse Proxy"]
  BR -->|"POST /api/* + W3C traceparent"| RP
  BR -.->|"POST /otlp/v1/traces & /otlp/v1/logs"| RP
  RP -->|"Proxy /api/*"| API["Backend API Service"]
  RP -.->|"Strip /otlp -> Proxy /v1/*"| COL["OpenTelemetry Collector (:4318)"]
```

Because static assets, `/api/*` calls, and `/otlp/*` exports all share one browser origin:

1. **Zero CORS configuration and zero `OPTIONS` preflights**: The browser treats both API calls and OTLP HTTP/JSON
   exports as same-origin requests, keeping the telemetry collector bound strictly to the internal container network.
2. **Automatic W3C `traceparent` stitching**: Standard browser `fetch` instrumentation attaches the active W3C
   `traceparent` and `baggage` headers to same-origin requests automatically, linking browser interaction spans to
   backend HTTP server spans and downstream database spans under a single `traceId`.
3. **Self-instrumentation loop prevention**: Excluding the `/otlp/` path prefix in the browser `fetch` instrumentation
   ensures that exporting spans or logs never creates recursive child spans.

### External Sources & Ecosystem Practice

- [W3C Trace Context Specification](https://www.w3.org/TR/trace-context/) — Wire format for the `traceparent` and
  `tracestate` HTTP headers propagated from browser `fetch()` calls into backend services.
- [OpenTelemetry Browser Instrumentation Overview](https://opentelemetry.io/docs/languages/js/getting-started/browser/)
  — Browser trace context propagation, `FetchInstrumentation`, and OTLP/HTTP export patterns.
- [OpenTelemetry Collector OTLP HTTP Receiver](https://github.com/open-telemetry/opentelemetry-collector/tree/main/receiver/otlpreceiver)
  — Standard `/v1/traces` and `/v1/logs` OTLP/HTTP ingestion endpoints on port `4318`.

### In Observe-It

In Observe-It, the **Storefront** (`storefront/`) runs behind an unprivileged Nginx reverse proxy
(`nginx/nginx-unprivileged:1.31.10-alpine-slim`) configured in
[`storefront/nginx.conf`](https://github.com/PawelBalcerek/observe-it/blob/main/storefront/nginx.conf), with an
identical proxy layout in
[`storefront/vite.config.ts`](https://github.com/PawelBalcerek/observe-it/blob/main/storefront/vite.config.ts) for
local `pnpm dev` sessions:

```nginx
location /api/ {
    set $observed_app_upstream http://observed-app:8080;
    proxy_pass $observed_app_upstream;
}

location /otlp/ {
    set $otel_collector_upstream http://otel-collector:4318;
    rewrite ^/otlp/(.*)$ /$1 break;
    proxy_pass $otel_collector_upstream;
}
```

Nginx uses Docker's embedded DNS resolver (`resolver 127.0.0.11 valid=10s ipv6=off`) with upstream variables so the
container starts cleanly even if upstreams restart, exposes `/healthz` for container health checks, serves hashed
`/assets/*` with `immutable` caching, and falls back to `/index.html` for React Router SPA routes.

Because `FetchInstrumentation` targets same-origin `/api/orders*` calls while ignoring `/\/otlp\//`, every browser
checkout request carries W3C `traceparent` directly into the **Observed App**, producing an unbroken
`storefront` → `observed-app` → `mongodb` trace across the **SS4O Traces Index**, **APM Span Index**, and **APM Service
Map Index**. For the full architectural trade-offs behind this proxy boundary, see
[ADR-0014: Storefront Browser OpenTelemetry Instrumentation and Same-Origin Reverse Proxy](../adr/0014-storefront-browser-telemetry-and-same-origin-proxy.md).

## Browser Tracing, Structured Logs, Core Web Vitals & Diagnostics

Browser observability spans three distinct signal shapes—interactive traces, structured error/lifecycle logs, and user
experience measurements (Core Web Vitals)—yet browser tabs behave very differently from long-lived backend processes.
Tabs open, suspend, navigate, and close unpredictably, and each tab observes high-cardinality page URLs and device
characteristics.

A disciplined browser telemetry pipeline reflects those runtime realities:

1. **Focused tracing with async context preservation**: Pair an explicit `TracerProvider`, `BatchSpanProcessor`, and
   OTLP/HTTP trace exporter with a zone-aware context manager and W3C `traceparent` / `baggage` propagators. Register
   only the auto-instrumentations that add diagnostic value (document load, `fetch`, and scoped user interactions such
   as `click` and `submit`) alongside targeted custom domain spans for multi-step user journeys.
2. **Structured browser logs and crash capture**: Route unhandled global errors (`window.error`,
   `window.unhandledrejection`), UI framework Error Boundary crashes (with component stacks), and structured domain
   failure logs through an OTLP `LoggerProvider`. Attach the active trace context (`traceId`, `spanId`) and flush
   batches on `pagehide` and `visibilitychange` (`hidden`) so closing a tab does not silently drop crash reports.
3. **Core Web Vitals as structured log events rather than raw Prometheus metrics**: Core Web Vitals (`LCP`, `INP`,
   `CLS`, `FCP`, `TTFB`) are per-navigation observations carrying high-cardinality attributes (`url.path`,
   `navigation_type`, unique metric IDs). Pushing raw per-tab metrics via a browser metrics SDK into a cumulative
   time-series store like Prometheus causes unbounded series churn and broken counter resets across short-lived tabs.
   Emitting each Web Vital as a structured `browser.web_vital` log event into an indexed log store preserves full
   per-page attribution and `traceId` correlation, while span-derived RED metrics (Rate, Error, Duration) populate the
   time-series store automatically from browser trace spans.
4. **Dedicated diagnostics surface**: Providing a deterministic diagnostics route that can trigger a controlled
   main-thread pause (to exercise `INP` telemetry) and a recoverable UI render crash (to exercise Error Boundary
   capture) allows engineers to verify the entire browser telemetry pipeline on demand without introducing bugs into
   core user flows.

### External Sources & Ecosystem Practice

- [OpenTelemetry Semantic Conventions for Browser Web Vitals](https://opentelemetry.io/docs/specs/semconv/browser/browser-events/)
  — Event naming (`browser.web_vital`) and attribute conventions for reporting Core Web Vitals over OTLP logs/events.
- [Google `web-vitals` Library](https://github.com/GoogleChrome/web-vitals) — Field measurement callbacks (`onLCP`,
  `onINP`, `onCLS`, `onFCP`, `onTTFB`) aligned with Chrome UX Report thresholds.
- [OpenTelemetry JavaScript SDK (`opentelemetry-js`)](https://github.com/open-telemetry/opentelemetry-js) — Modular
  `@opentelemetry/sdk-trace` and `@opentelemetry/sdk-logs` packages and `BatchSpanProcessor` / `BatchLogRecordProcessor`
  APIs.

### In Observe-It

All OpenTelemetry and `web-vitals` dependencies in the **Storefront** are isolated behind
[`storefront/src/telemetry/`](https://github.com/PawelBalcerek/observe-it/tree/main/storefront/src/telemetry) (enforced
by Biome `noRestrictedImports` so UI feature modules never import SDK packages directly):

- **SDK bootstrap (`bootstrap.ts` & `config.ts`)**:
  [`storefront/src/telemetry/bootstrap.ts`](https://github.com/PawelBalcerek/observe-it/blob/main/storefront/src/telemetry/bootstrap.ts)
  initializes OTel JS v3 `@opentelemetry/sdk-trace` (`TracerProvider` + `BatchSpanProcessor` → `/otlp/v1/traces`,
  500 ms delay) and `@opentelemetry/sdk-logs` (`LoggerProvider` + `BatchLogRecordProcessor` → `/otlp/v1/logs`). Resource
  attributes set `service.name="storefront"`, `service.version` from `VITE_APP_VERSION`, and
  `deployment.environment.name="local"`, enriched with `@opentelemetry/opentelemetry-browser-detector`
  (`browser.platform`, `browser.language`, `browser.brands`, `browser.mobile`, `user_agent.original`). A
  `StorefrontContextManager` extends `ZoneContextManager` with a domain span context fallback so async `fetch()` calls
  reliably inherit active custom spans (`storefront.checkout.start` and `storefront.checkout.complete` in
  [`spans.ts`](https://github.com/PawelBalcerek/observe-it/blob/main/storefront/src/telemetry/spans.ts)). Global
  `pagehide` and `visibilitychange` listeners invoke `forceFlush()` on both providers.
- **Core Web Vitals into the SS4O Log Index (`webVitals.ts`)**:
  [`storefront/src/telemetry/webVitals.ts`](https://github.com/PawelBalcerek/observe-it/blob/main/storefront/src/telemetry/webVitals.ts)
  subscribes to `onLCP`, `onCLS` (`reportAllChanges: true`), `onINP` (`reportAllChanges: true`), `onFCP`, and `onTTFB`,
  emitting each callback as a `browser.web_vital` log event into `ss4o_logs-*`:

  ```ts
  logger.emit({
    eventName: TELEMETRY_CONFIG.events.webVital, // "browser.web_vital"
    severityNumber: SeverityNumber.INFO,
    severityText: "INFO",
    body: `Web Vital ${metric.name}: ${metric.value} (${metric.rating})`,
    attributes: {
      "browser.web_vital.name": metric.name,
      "browser.web_vital.value": metric.value,
      "browser.web_vital.delta": metric.delta,
      "browser.web_vital.id": metric.id,
      "browser.web_vital.rating": metric.rating,
      "browser.web_vital.navigation_type": metric.navigationType,
      "url.full": url?.href ?? window.location.href,
      "url.path": url?.pathname ?? window.location.pathname,
    },
  });
  ```

  [`docker/opensearch/index-template.json`](https://github.com/PawelBalcerek/observe-it/blob/main/docker/opensearch/index-template.json)
  explicitly maps `attributes.browser.web_vital.*` (`value` and `delta` as `double`, `name`, `rating`, and
  `navigation_type` as `keyword`) alongside `attributes.url.*` and `resource.browser.*`, while
  `observe-it-logs-pipeline` promotes `service`, `level`, `message`, and `exception` identically to JVM logs. The
  **Storefront** deliberately omits `@opentelemetry/sdk-metrics`; `storefront` RED metrics appear in the **Prometheus
  Metrics Store** automatically via Data Prepper's `otel_apm_service_map` pipeline.
- **Error Boundary crashes & global error logging (`AppErrorBoundary.tsx` & `logs.ts`)**:
  [`storefront/src/app/AppErrorBoundary.tsx`](https://github.com/PawelBalcerek/observe-it/blob/main/storefront/src/app/AppErrorBoundary.tsx)
  catches React render exceptions in `componentDidCatch` and calls `recordRenderError(error, info.componentStack)` in
  [`logs.ts`](https://github.com/PawelBalcerek/observe-it/blob/main/storefront/src/telemetry/logs.ts), emitting an
  `ERROR` OTLP log with `error.source: "react.error_boundary"`, `exception.type`, `exception.message`,
  `exception.stacktrace` (promoted to top-level `exception` by `observe-it-logs-pipeline`), `react.component_stack`,
  and `url.path`. Global `window.error` and `window.unhandledrejection` handlers route through `recordUnhandledError`,
  while checkout failures call `recordOrderFailureLog` (marking the active span with `recordException` and
  `SpanStatusCode.ERROR`).
- **Diagnostics route (`/diagnostics`)**:
  [`storefront/src/features/diagnostics/DiagnosticsPage.tsx`](https://github.com/PawelBalcerek/observe-it/blob/main/storefront/src/features/diagnostics/DiagnosticsPage.tsx)
  exposes two deterministic triggers: **Simulate Slow Interaction** (a synchronous ~250 ms main-thread block that
  produces a measurable `INP` `browser.web_vital` event) and **Trigger Render Error** (which throws `"Simulated
  diagnostics render error"` inside a child component so `AppErrorBoundary` captures, logs, and recovers via **Reset**).
- **In-memory Vitest verification**:
  [`storefront/src/telemetry/telemetry.test.ts`](https://github.com/PawelBalcerek/observe-it/blob/main/storefront/src/telemetry/telemetry.test.ts)
  injects custom in-memory `SpanProcessor` and `LogRecordProcessor` instances into `initTelemetry()` via
  [`testing.ts`](https://github.com/PawelBalcerek/observe-it/blob/main/storefront/src/telemetry/testing.ts) to verify
  span hierarchy, `traceparent` propagation, `browser.web_vital` emission, and Error Boundary crash logs without a live
  Collector.

See [ADR-0014](../adr/0014-storefront-browser-telemetry-and-same-origin-proxy.md) for the full decision record.

## Coexisting Uninstrumented Browser Traffic Generation

Observing a browser application continuously in a local sandbox or staging environment requires automated browser
sessions, because manual clicking leaves dashboards sparse and misses infrequent error paths. However, driving real
browser sessions differs fundamentally from direct HTTP API load generation: headless browsers consume significantly
more RAM per session, leak memory over long runs if contexts and browser processes are not recycled, and should not
emit their own telemetry spans if the goal is to model real end-user browsers as the trace origin.

Pairing a lightweight, uninstrumented headless browser runner alongside an existing direct-API traffic generator solves
both problems cleanly:

1. **Uninstrumented browser driver**: Keeping the browser automation process free of OpenTelemetry SDKs ensures every
   distributed trace starts cleanly inside the browser application itself, preserving an accurate service map where the
   frontend is the entry node rather than a synthetic test harness.
2. **Correlation via browser context headers**: Attaching a scenario or journey correlation header at the isolated
   `BrowserContext` level propagates that tag across every document request and API call initiated during the journey
   without modifying application UI code.
3. **Strict memory hygiene**: Running each journey in a fresh `BrowserContext` (clearing cookies, storage, and DOM
   state), navigating to `about:blank` with a brief flush window before closing the context (so `pagehide` telemetry
   flushes), and recycling the underlying headless browser process after a bounded number of journeys prevents
   unbounded Chromium RSS growth. Pair the container with an init process (`init: true`) to reap zombie renderer
   processes and adequate `/dev/shm` (`shm_size: 256m`) to avoid Chromium tab crashes.
4. **Interactive HTTP control plane**: Exposing lightweight health, status, pause/resume, and on-demand journey trigger
   endpoints lets operators quiet background browser traffic during manual debugging or trigger a single deterministic
   journey on demand.

### External Sources & Ecosystem Practice

- [Playwright `BrowserContext` Isolation](https://playwright.dev/docs/browser-contexts) — Isolated browser sessions,
  `extraHTTPHeaders`, and clean teardown semantics.
- [Playwright Docker Guidance](https://playwright.dev/docs/docker) — Using `--init` (PID 1 zombie reaping) and
  `--shm-size` for stable containerized headless Chromium execution.

### In Observe-It

Observe-It implements this pattern in
[`browser-traffic-generator/`](https://github.com/PawelBalcerek/observe-it/tree/main/browser-traffic-generator) as an
independent Node.js/TypeScript `pnpm` package running `playwright-core` with `chromium-headless-shell`
(`playwright-core install --only-shell --with-deps chromium` in
[`browser-traffic-generator/Dockerfile`](https://github.com/PawelBalcerek/observe-it/blob/main/browser-traffic-generator/Dockerfile)):

- **Coexistence & uninstrumented invariant**: The Kotlin **Traffic Generator** (`:8081`) continues driving high-rate
  direct API traffic across all seven backend **Checkout Scenario** paths (including `INVALID_STATE_TRANSITION`), while
  the **Browser Traffic Generator** (`:8082`) drives real headless Chromium clicks against the **Storefront**
  (`http://storefront:8080`). `browser-traffic-generator/` has zero `@opentelemetry/*` dependencies (enforced by Biome
  `noRestrictedImports`), so the **APM Service Map Index** cleanly displays both `storefront` → `observed-app` →
  `mongodb` and `traffic-generator` → `observed-app` → `mongodb`.
- **Weighted browser journeys & `X-Checkout-Scenario` header**:
  [`scenarios.ts`](https://github.com/PawelBalcerek/observe-it/blob/main/browser-traffic-generator/src/scenarios.ts) and
  [`journeys.ts`](https://github.com/PawelBalcerek/observe-it/blob/main/browser-traffic-generator/src/journeys.ts) run
  seven weighted browser journeys sequentially (default 5–10 s delay between journeys):

| Browser Journey           | Weight | `X-Checkout-Scenario` Header | Storefront UI Flow                                                                     |
| :------------------------ | :----- | :--------------------------- | :------------------------------------------------------------------------------------- |
| `HAPPY_PATH`              | 52%    | `HAPPY_PATH`                 | Add `Telemetry Ceramic Mug` → Cart → Checkout (`Credit Card`) → Shipped                |
| `LOW_STOCK_WARNING`       | 15%    | `LOW_STOCK_WARNING`          | Add `OpenTelemetry Mechanical Keycap Set` (`SKU-LOW-STOCK`) → Checkout → Shipped       |
| `OUT_OF_STOCK`            | 10%    | `OUT_OF_STOCK`               | Add `Limited Edition Collector Pin` (`SKU-OUT-OF-STOCK`) → Cart → Failed reservation   |
| `PAYMENT_DECLINED`        | 8%     | `PAYMENT_DECLINED`           | Add `Telemetry Ceramic Mug` → Checkout (`Test Card — Declined`) → Failed               |
| `BUYER_CANCELLATION`      | 6%     | `BUYER_CANCELLATION`         | Add `Distributed Trace Hoodie` → Checkout → **Cancel Order** → Cancelled               |
| `PAYMENT_GATEWAY_TIMEOUT` | 5%     | `PAYMENT_GATEWAY_TIMEOUT`    | Add `Telemetry Ceramic Mug` → Checkout (`Test Gateway — Timeout`) → 504 Failed         |
| `BROWSER_DIAGNOSTICS`     | 4%     | *(omitted)*                  | Open `/diagnostics` → **Simulate Slow Interaction** → **Trigger Render Error** → Reset |

- **Session lifecycle & memory hygiene**:
  [`browserLifecycle.ts`](https://github.com/PawelBalcerek/observe-it/blob/main/browser-traffic-generator/src/browserLifecycle.ts)
  opens a fresh `BrowserContext` per journey (attaching `extraHTTPHeaders: { "X-Checkout-Scenario": <scenario> }` for
  checkout journeys so the **Observed App**'s `MdcCorrelationFilter` correlates browser-driven orders identically to
  API-driven orders). In its `finally` block, it waits `600 ms` so in-flight `FetchInstrumentation` `CLIENT` spans end
  and flush before teardown, navigates to `about:blank`, waits another `600 ms` so the **Storefront**'s `pagehide`
  handler flushes pending OTLP trace and log batches, closes the context, and recycles the underlying Chromium `Browser`
  process every `75` journeys (configurable via `BROWSER_TRAFFIC_RECYCLE_AFTER_JOURNEYS`).
- **HTTP control API (`:8082`)**:
  [`controlServer.ts`](https://github.com/PawelBalcerek/observe-it/blob/main/browser-traffic-generator/src/controlServer.ts)
  uses Node's built-in `node:http` module to expose `GET /health`, `GET /status`, `POST /pause`, `POST /resume`, and
  `POST /trigger/{scenario}` (serialized against the background loop in
  [`trafficRunner.ts`](https://github.com/PawelBalcerek/observe-it/blob/main/browser-traffic-generator/src/trafficRunner.ts)).
  In [`docker-compose.yml`](https://github.com/PawelBalcerek/observe-it/blob/main/docker-compose.yml), the service runs
  with `mem_limit: 768m`, `shm_size: 256m`, and `init: true`, and can be opted out on memory-constrained laptops via
  `BROWSER_TRAFFIC_AUTO_START=false` or `docker compose up --scale browser-traffic-generator=0`.

See [ADR-0015: Coexisting Uninstrumented Browser Traffic Generator](../adr/0015-coexisting-uninstrumented-browser-traffic-generator.md)
for the complete decision rationale and rejected alternatives.
