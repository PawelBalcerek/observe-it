# 0015. Coexisting Uninstrumented Browser Traffic Generator

**Status:** Accepted

## Context

With the **Storefront** SPA emitting browser traces, logs, and Core Web Vitals, a local stack started with
`docker compose up` would display empty browser dashboards and no `storefront` → `observed-app` edges in the **APM
Service Map Index** unless a human manually clicks through checkout flows. At the same time, Observe-It already runs
the Kotlin/Spring Boot **Traffic Generator** ([ADR-0004](0004-out-of-process-traffic-generator.md)) to drive steady
direct API traffic—including backend-only edge cases such as `INVALID_STATE_TRANSITION` that a well-behaved UI prevents
by disabling invalid actions.

Adding automated browser traffic raises two architectural questions: whether to replace or extend the Kotlin **Traffic
Generator** (for example via Playwright-Java inside the JVM container), and whether the browser automation runner
itself should emit OpenTelemetry spans.

## Decision

We add a standalone, uninstrumented Node.js/TypeScript **Browser Traffic Generator** (`browser-traffic-generator/`)
that coexists alongside the existing Kotlin **Traffic Generator**:

1. **Coexistence with the Kotlin Traffic Generator**:
   `traffic-generator` remains unchanged for high-rate direct API traffic and backend-only edge cases
   (`INVALID_STATE_TRANSITION`). `browser-traffic-generator` runs as an independent `pnpm` package (zero shared
   workspace coupling to `storefront/`) using `playwright-core` and `chromium-headless-shell` (`--only-shell`) to drive
   real browser sessions against `http://storefront:8080`.
2. **Strictly uninstrumented runner**:
   `browser-traffic-generator` has zero `@opentelemetry/*` dependencies (enforced by Biome `noRestrictedImports`) and
   emits no OTLP telemetry of its own. Every browser trace therefore originates cleanly from `storefront`, producing a
   dual-entry **APM Service Map Index** topology (`storefront` → `observed-app` → `mongodb` alongside
   `traffic-generator` → `observed-app` → `mongodb`) without synthetic-runner noise.
3. **Scenario scope, correlation header, and memory hygiene**:
   The runner drives the six UI-realistic **Checkout Scenario** paths (`HAPPY_PATH`, `LOW_STOCK_WARNING`,
   `OUT_OF_STOCK`, `PAYMENT_DECLINED`, `PAYMENT_GATEWAY_TIMEOUT`, `BUYER_CANCELLATION`) plus `BROWSER_DIAGNOSTICS`
   (`/diagnostics` slow INP interaction + React Error Boundary crash and recovery) at a low sequential cadence
   (default 5–10 s delay). Each journey runs in a fresh `BrowserContext` configured with `extraHTTPHeaders: {
   "X-Checkout-Scenario": <scenario> }` (omitted for `BROWSER_DIAGNOSTICS`), waits briefly before and after navigating
   to `about:blank` before closing the context so in-flight `fetch` spans and `pagehide` OTLP batches flush, and
   recycles the underlying Chromium `Browser` process every 75 journeys (configurable via
   `BROWSER_TRAFFIC_RECYCLE_AFTER_JOURNEYS`).
4. **Lightweight HTTP control API and bounded container footprint**:
   A built-in Node `http` server on `:8082` exposes `GET /health`, `GET /status`, `POST /pause`, `POST /resume`, and
   `POST /trigger/{scenario}`. In
   [`docker-compose.yml`](https://github.com/PawelBalcerek/observe-it/blob/main/docker-compose.yml), the container runs
   enabled by default with `mem_limit: 768m`, `shm_size: 256m`, and `init: true`, while supporting opt-out via
   `BROWSER_TRAFFIC_AUTO_START=false` or `docker compose up --scale browser-traffic-generator=0`.

## Considered Options

1. **Replacing the Kotlin Traffic Generator with browser-only traffic**:
   Replacing `traffic-generator` was rejected because headless Chromium cannot sustain high request rates within a
   local laptop memory budget and cannot exercise backend-only API edge cases like `INVALID_STATE_TRANSITION` without
   bypassing the UI.
2. **Embedding Playwright-Java inside the existing Kotlin Traffic Generator**:
   Embedding browser automation into `traffic-generator` was rejected because the JVM container attaches the
   OpenTelemetry Java Agent globally, which would pollute traces and inflate the `traffic-generator` image and heap
   with Chromium binaries and driver dependencies.
3. **Instrumenting the Browser Traffic Generator with OpenTelemetry**:
   Instrumenting the Playwright runner was rejected because real end-user browsers are not driven by an instrumented
   caller; adding a `browser-traffic-generator` root service would distort the **APM Service Map Index** instead of
   showing `storefront` as the true browser entry point.

## Consequences

- **Good, because** `storefront` dashboards, Core Web Vitals, browser error logs, and the `storefront` → `observed-app`
  → `mongodb` APM edge populate automatically on `docker compose up` with zero manual clicking.
- **Good, because** keeping the runner uninstrumented preserves a realistic **APM Service Map Index** where browser
  traces start at `storefront` and API traces start at `traffic-generator`.
- **Good, because** fresh `BrowserContext` isolation per journey, `init: true` zombie reaping, `shm_size: 256m`, and
  periodic `Browser` recycling prevent Chromium memory creep in long-running local sessions.
- **Bad, because** running headless Chromium increases the default local Docker Compose memory footprint by `768m`
  (plus `256m` shared memory), though memory-constrained hosts can pause or scale it to zero.
- **Neutral, because** `browser-traffic-generator` duplicates a small set of scenario weights independently of
  `traffic-generator` so both services remain decoupled across stacks.
