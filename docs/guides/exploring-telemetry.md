# Checkout Scenarios & Dashboards Walkthrough

## Synthetic Workload Generation & Scenario-Driven Telemetry

Validating observability pipelines, alerting rules, and incident diagnosis workflows requires realistic synthetic
workload across both steady-state operations and complex failure modes. In cloud-native distributed systems, relying on
sporadic ad-hoc manual testing or uncoordinated traffic bursts fails to provide predictable operational distributions.
Without continuous synthetic traffic, downstream aggregation pipelines and log indexes remain unexercised, leaving
mapping errors, ingest bottlenecks, and missing correlation keys undiscovered until production incidents occur.

Reliable telemetry validation pairs continuous, weighted background traffic with deterministic on-demand scenario
triggers:

```mermaid
flowchart LR
  subgraph WG["Workload Generation Architecture"]
    direction TB
    BG["Weighted Background Traffic\n(Steady-State Distributions)"]
    OD["On-Demand Scenario Triggers\n(Deterministic Debugging)"]
  end

  subgraph SUT["Target Application Services"]
    direction TB
    API["Ingress Controller"]
    DOM["Domain State Machine\n(Multi-Step Lifecycle)"]
  end

  subgraph TEL["Telemetry Ingest & Analytics"]
    direction TB
    COL["OpenTelemetry Collector"]
    IDX["Centralized Log Index\n(SS4O / Structured Documents)"]
    DSH["Search Dashboards & DQL"]
  end

  BG -->|"Continuous HTTP Requests"| API
  OD -->|"Synchronous Edge-Case Trigger"| API
  API --> DOM
  DOM -.->|"Correlated OTLP Telemetry"| COL
  COL --> IDX
  DSH -->|"Query & Discover"| IDX
```

Continuous background workload models realistic operational distributions by executing a weighted mix of normal
operations, recoverable client-side warnings, and transient infrastructure errors. This continuous flow exercises
telemetry processors, batch buffers, and dashboard aggregations under predictable load. Conversely, on-demand scenario
triggers enable engineers to synchronously execute specific edge cases on command, isolating reproduction steps and
immediately capturing generated correlation identifiers for targeted investigation.

Multi-step transactional workflows progress through discrete state machines where each transition represents an
observable lifecycle milestone. Synthetic workload runners drive these multi-step transitions, attaching contextual
correlation identifiers (`request.id`, `transaction.id`, `user.id`, `scenario.id`) alongside native numeric attributes
(monetary amounts, item counts, service latencies) and disciplined log severity levels (`INFO` for milestones, `WARN`
without stacktraces for expected business rejections, and `ERROR` with stacktraces for downstream system failures).

### External Sources & Ecosystem Practice

- [OpenTelemetry Demo Load Generator](https://opentelemetry.io/docs/demo/services/load-generator/) — Architectural
  reference implementation running continuous synthetic user sessions and scenario-driven edge cases to populate
  distributed traces, metrics, and logs across multi-service topologies.
- [OpenTelemetry Semantic Conventions for Exceptions](https://opentelemetry.io/docs/specs/semconv/exceptions/exceptions-logs/)
  — Standard conventions for recording errors, warnings, and exception stack traces on log events.

### In Observe-It

In Observe-It, the **Traffic Generator** operates as an independent out-of-process Spring Boot companion service driving
the **Observed App** over HTTP, as codified in
[ADR-0004: Out-of-Process Traffic Generator Service](../adr/0004-out-of-process-traffic-generator.md).

Customer **Order** processing follows a strict state transition lifecycle modeled in
[`Order.kt`](https://github.com/PawelBalcerek/observe-it/blob/main/observed-app/src/main/kotlin/com/observeit/observedapp/order/domain/Order.kt):

```mermaid
flowchart TD
  CREATED["CREATED"] -->|"reserve"| RESERVED["RESERVED"]
  RESERVED -->|"pay"| PAID["PAID"]
  PAID -->|"ship"| SHIPPED["SHIPPED"]
  CREATED -->|"cancel"| CANCELLED["CANCELLED"]
  RESERVED -->|"cancel"| CANCELLED
  CREATED -->|"fail (out of stock)"| FAILED["FAILED"]
  RESERVED -->|"fail (payment decline / timeout)"| FAILED
```

The **Traffic Generator** executes seven distinct **Checkout Scenario** paths defined in
[`CheckoutScenario.kt`](https://github.com/PawelBalcerek/observe-it/blob/main/traffic-generator/src/main/kotlin/com/observeit/trafficgenerator/traffic/domain/CheckoutScenario.kt)
using discrete inverse-transform sampling in
[`WeightedScenarioSelector.kt`](https://github.com/PawelBalcerek/observe-it/blob/main/traffic-generator/src/main/kotlin/com/observeit/trafficgenerator/traffic/domain/WeightedScenarioSelector.kt)
and multi-step execution in
[`CheckoutScenarioRunner.kt`](https://github.com/PawelBalcerek/observe-it/blob/main/traffic-generator/src/main/kotlin/com/observeit/trafficgenerator/traffic/domain/CheckoutScenarioRunner.kt):

| Checkout Scenario          | Weight | State Progression                                     | HTTP Status | Log Level       | Key Telemetry Attributes & Behavior                                                                                                |
| :------------------------- | :----- | :---------------------------------------------------- | :---------- | :-------------- | :--------------------------------------------------------------------------------------------------------------------------------- |
| `HAPPY_PATH`               | 55%    | `CREATED` → `RESERVED` → `PAID` → `SHIPPED`           | 200         | `INFO`          | `order.id`, `order.state`, `order.total_amount`, `payment.method: "CREDIT_CARD"`, `shipping.method: "STANDARD"`                    |
| `LOW_STOCK_WARNING`        | 15%    | `CREATED` → `RESERVED` → `PAID` → `SHIPPED`           | 200         | `WARN` / `INFO` | `inventory.sku: "SKU-LOW-STOCK"`, `inventory.available_quantity`, `inventory.requested_quantity` (business warning, no stacktrace) |
| `OUT_OF_STOCK`             | 10%    | `CREATED` → `FAILED`                                  | 422         | `WARN`          | `error.type: "OUT_OF_STOCK"`, `inventory.sku: "SKU-OUT-OF-STOCK"` (business rejection, no stacktrace)                              |
| `PAYMENT_DECLINED`         | 8%     | `CREATED` → `RESERVED` → `FAILED`                     | 422         | `WARN`          | `error.type: "PAYMENT_DECLINED"`, `payment.method: "DECLINED_CARD"` (business rejection, no stacktrace)                            |
| `PAYMENT_GATEWAY_TIMEOUT`  | 5%     | `CREATED` → `RESERVED` → `FAILED`                     | 504         | `ERROR`         | `error.type: "GATEWAY_TIMEOUT"`, `payment.method: "TIMEOUT_GATEWAY"`, `payment.latency_ms >= 1500`, Java exception stack trace     |
| `BUYER_CANCELLATION`       | 5%     | `CREATED` → `RESERVED` → `CANCELLED`                  | 200         | `INFO`          | `cancellation.reason: "BUYER_CANCELLATION"`, `order.previous_state: "RESERVED"`                                                    |
| `INVALID_STATE_TRANSITION` | 2%     | `CREATED` → `RESERVED` → `CANCELLED` → rejected `pay` | 409         | `WARN`          | `error.type: "INVALID_STATE_TRANSITION"`, `order.attempted_action: "pay"` (business rejection, no stacktrace)                      |

## Controlling Traffic & Triggering Scenarios On Demand

Production-grade observability testbeds require dynamic workload controls. When investigating an anomaly or inspecting
a specific log trail in analytical dashboards, continuous background load can inject excessive log volume that obscures
the event sequence under scrutiny. Conversely, validating throughput limits or load-shedding behaviors demands
adjusting generation rates without redeploying services.

Exposing an interactive runtime control plane provides three operational capabilities:

1. **Background Noise Management**: Pausing and resuming background workers dynamically allows engineers to quiet the
   environment during manual inspections and resume continuous load once debugging completes.
2. **Dynamic Workload Tuning**: Adjusting request rates (events per second) and worker concurrency on running instances
   enables performance calibration and backpressure verification without container restarts.
3. **Synchronous Scenario Execution**: Triggering a single scenario on demand executes the end-to-end workflow
   synchronously, immediately returning generated transaction and correlation tokens (such as entity IDs, tenant IDs,
   or trace context) to the caller for direct pivot queries in log exploration tools.

### In Observe-It

Observe-It provides an interactive REST control plane in
[`TrafficController.kt`](https://github.com/PawelBalcerek/observe-it/blob/main/traffic-generator/src/main/kotlin/com/observeit/trafficgenerator/traffic/api/TrafficController.kt)
exposed on the **Traffic Generator** at `http://localhost:8081/api/traffic`:

1. **Inspecting workload status (`GET /api/traffic/status`)**: Retrieve current generator execution state, configured
   request rate, worker concurrency, and aggregate execution counts across all seven scenarios:

   ```bash
   curl -s http://localhost:8081/api/traffic/status
   ```

   Sample JSON response (`TrafficStatusResponse`):

   ```json
   {
     "running": true,
     "paused": false,
     "ordersPerSecond": 1.0,
     "concurrency": 2,
     "scenarioExecutionCounts": {
       "HAPPY_PATH": 142,
       "LOW_STOCK_WARNING": 38,
       "OUT_OF_STOCK": 26,
       "PAYMENT_DECLINED": 21,
       "PAYMENT_GATEWAY_TIMEOUT": 13,
       "BUYER_CANCELLATION": 13,
       "INVALID_STATE_TRANSITION": 5
     }
   }
   ```

2. **Triggering a scenario synchronously (`POST /api/traffic/trigger/{scenario}`)**: Synchronously execute any of the
   seven **Checkout Scenario** paths (`HAPPY_PATH`, `LOW_STOCK_WARNING`, `OUT_OF_STOCK`, `PAYMENT_DECLINED`,
   `PAYMENT_GATEWAY_TIMEOUT`, `BUYER_CANCELLATION`, `INVALID_STATE_TRANSITION`). The endpoint returns the generated
   correlation keys and final **Order State**:

   ```bash
   curl -s -X POST http://localhost:8081/api/traffic/trigger/PAYMENT_GATEWAY_TIMEOUT
   ```

   Sample JSON response (`TriggerScenarioResponse`):

   ```json
   {
     "scenario": "PAYMENT_GATEWAY_TIMEOUT",
     "orderId": "ord-7f3b89a2-4c1e-42f0-91a5-8d1e23f0a1b2",
     "customerId": "cust-a91f3c82",
     "finalState": "FAILED",
     "success": true
   }
   ```

3. **Pausing background workload (`POST /api/traffic/pause`)**: Pause continuous virtual-thread background workers to
   inspect telemetry without new background entries:

   ```bash
   curl -s -X POST http://localhost:8081/api/traffic/pause
   ```

   Sample JSON response:

   ```json
   {
     "running": true,
     "paused": true,
     "ordersPerSecond": 1.0,
     "concurrency": 2,
     "scenarioExecutionCounts": { ... }
   }
   ```

4. **Resuming background workload (`POST /api/traffic/resume`)**: Resume background generation when investigation
   concludes:

   ```bash
   curl -s -X POST http://localhost:8081/api/traffic/resume
   ```

   Sample JSON response:

   ```json
   {
     "running": true,
     "paused": false,
     "ordersPerSecond": 1.0,
     "concurrency": 2,
     "scenarioExecutionCounts": { ... }
   }
   ```

5. **Adjusting workload rate and concurrency (`POST /api/traffic/rate`)**: Dynamically tune background target orders
   per second or worker concurrency:

   ```bash
   curl -s -X POST http://localhost:8081/api/traffic/rate \
     -H "Content-Type: application/json" \
     -d '{"ordersPerSecond": 5.0, "concurrency": 4}'
   ```

   Sample JSON response (`UpdateTrafficRateResponse`):

   ```json
   {
     "ordersPerSecond": 5.0,
     "concurrency": 4
   }
   ```

#### Controlling Browser Traffic (`:8082`) & Manual Storefront Exploration (`:3000`)

Alongside the Kotlin **Traffic Generator**, the **Storefront** (`http://localhost:3000`) lets you click through real
browser checkout flows—catalog (`/`) including `SKU-LOW-STOCK` (`OpenTelemetry Mechanical Keycap Set`) and
`SKU-OUT-OF-STOCK` (`Limited Edition Collector Pin`), cart (`/cart`), checkout (`/checkout/:orderId` with `Credit
Card`, `Test Card — Declined`, `Test Gateway — Timeout`, or **Cancel Order**), order confirmation
(`/orders/:orderId`), and `/diagnostics` (**Simulate Slow Interaction** for a ~250 ms main-thread INP block and
**Trigger Render Error** for React Error Boundary capture and recovery).

For automated browser sessions, the **Browser Traffic Generator** exposes its HTTP control API in
[`controlServer.ts`](https://github.com/PawelBalcerek/observe-it/blob/main/browser-traffic-generator/src/controlServer.ts)
at `http://localhost:8082`:

1. **Check health and runner status (`GET /health`, `GET /status`)**:

   ```bash
   curl -s http://localhost:8082/health
   curl -s http://localhost:8082/status
   ```

   Sample JSON response from `GET /status`:

   ```json
   {
     "running": true,
     "paused": false,
     "inFlight": false,
     "totalJourneys": 18,
     "countsByScenario": {
       "HAPPY_PATH": 9,
       "LOW_STOCK_WARNING": 3,
       "OUT_OF_STOCK": 2,
       "PAYMENT_DECLINED": 1,
       "PAYMENT_GATEWAY_TIMEOUT": 1,
       "BUYER_CANCELLATION": 1,
       "BROWSER_DIAGNOSTICS": 1
     },
     "lastOutcome": {
       "scenario": "HAPPY_PATH",
       "status": "SUCCESS",
       "durationMs": 2140,
       "finishedAt": "2026-11-28T18:42:10.123Z"
     },
     "lastError": null
   }
   ```

2. **Pause or resume background browser journeys (`POST /pause`, `POST /resume`)**:

   ```bash
   curl -s -X POST http://localhost:8082/pause
   curl -s -X POST http://localhost:8082/resume
   ```

3. **Trigger a deterministic browser journey on demand (`POST /trigger/{scenario}`)**: Execute any of the seven browser
   journeys (`HAPPY_PATH`, `LOW_STOCK_WARNING`, `OUT_OF_STOCK`, `PAYMENT_DECLINED`, `PAYMENT_GATEWAY_TIMEOUT`,
   `BUYER_CANCELLATION`, or `BROWSER_DIAGNOSTICS`) in a fresh `BrowserContext`:

   ```bash
   curl -s -X POST http://localhost:8082/trigger/BROWSER_DIAGNOSTICS
   curl -s -X POST http://localhost:8082/trigger/PAYMENT_GATEWAY_TIMEOUT
   ```

   Sample JSON response:

   ```json
   {
     "scenario": "BROWSER_DIAGNOSTICS",
     "status": "SUCCESS",
     "durationMs": 1985,
     "finishedAt": "2026-11-28T18:45:02.410Z"
   }
   ```

## Investigating Correlated Logs in OpenSearch Dashboards (DQL)

Log investigation in distributed architectures requires systematic exploration workflows. In systems emitting millions
of events, searching through raw, unindexed log streams or building queries from memory during an active outage is slow
and error-prone. Effective diagnostic workflows start from curated, high-level saved views and pivot down into specific
transaction timelines using correlation keys and typed query expressions.

A structured investigation workflow follows three principles:

1. **Curated Saved Views as Starting Points**: Pre-configured views provide instant visibility into broad categories of
   operational events—such as overall log streams, business warnings, server errors with stack traces, or scenario
   breakdowns—with pre-selected table columns tailored to that category.
2. **Correlation Key Pivots**: Ambient correlation identifiers (`entity.id`, `user.id`, `trace_id`) link log events
   across multiple decoupled services. Filtering by a single correlation key reconstructs the full chronological
   transaction narrative across service boundaries.
3. **Typed Numeric & Keyword Predicates**: Combining exact keyword terms (`service: "billing-service"`,
   `level: "WARN"`) with typed numeric comparisons (`http.server.duration_ms >= 1000`) isolates performance regressions
   and failure thresholds without full-text string matching ambiguities.

### External Sources & Ecosystem Practice

- [OpenSearch Dashboards Discover Guide](https://docs.opensearch.org/latest/dashboards/discover/index-discover/)
  — Inspecting documents, customizing table columns, applying filters, and saving search views in OpenSearch Dashboards.
- [OpenSearch Dashboards Query Language (DQL) Reference](https://docs.opensearch.org/latest/dashboards/dql/)
  — Syntax reference for boolean combinations, keyword equality, numeric range comparisons, and wildcard expressions.

### In Observe-It

Observe-It automatically provisions pre-configured saved searches into the `observe-it` **Observability Workspace** at
boot time via
[`docker/opensearch/saved-objects.ndjson`](https://github.com/PawelBalcerek/observe-it/blob/main/docker/opensearch/saved-objects.ndjson).
With the **Observability Workspace** enabled, **Explore → Logs** replaces the classic **Discover** entry in the left
navigation, while all six `ss4o_logs-*` saved searches remain accessible inside the workspace (via **Dashboards
Management → Saved Objects** or the **Explore** saved-search picker):

| Saved Search                       | DQL Filter Predicate                                                 | Selected Table Columns                                                                                                                                                                                           | Primary Operational Purpose                                                                    |
| :--------------------------------- | :------------------------------------------------------------------- | :--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | :--------------------------------------------------------------------------------------------- |
| `All Order Logs`                   | *(none / match all)*                                                 | `@timestamp`, `service`, `level`, `attributes.checkout.scenario`, `attributes.order.id`, `attributes.order.state`, `traceId`, `message`                                                                          | Live multi-service timeline across **Observed App**, **Traffic Generator**, and **Storefront** |
| `Warnings & Business Rejections`   | `level: "WARN"`                                                      | `@timestamp`, `attributes.checkout.scenario`, `attributes.order.id`, `attributes.error.type`, `attributes.inventory.sku`, `attributes.payment.method`, `attributes.order.attempted_action`, `message`            | Inspect expected business rule rejections without stacktraces                                  |
| `Gateway Timeouts & Stack Traces`  | `level: "ERROR"`                                                     | `@timestamp`, `attributes.order.id`, `attributes.error.type`, `attributes.payment.latency_ms`, `exception`, `message`                                                                                            | Triage downstream system timeouts, unhandled exceptions, and full Java stack traces            |
| `Checkout Scenario Explorer`       | `attributes.checkout.scenario: *`                                    | `@timestamp`, `attributes.checkout.scenario`, `service`, `level`, `attributes.order.id`, `attributes.order.state`, `attributes.order.total_amount`, `traceId`, `message`                                         | Filter and slice telemetry by specific **Checkout Scenario** tags                              |
| `Storefront Web Vitals`            | `attributes.browser.web_vital.name: *`                               | `@timestamp`, `attributes.browser.web_vital.name`, `attributes.browser.web_vital.value`, `attributes.browser.web_vital.rating`, `attributes.browser.web_vital.navigation_type`, `attributes.url.path`, `traceId` | Inspect Core Web Vitals (`LCP`, `INP`, `CLS`, `FCP`, `TTFB`) by route and rating               |
| `Storefront Browser Errors & Logs` | `service: "storefront" and not attributes.browser.web_vital.name: *` | `@timestamp`, `level`, `attributes.error.type`, `attributes.url.path`, `exception`, `traceId`, `message`                                                                                                         | Triage React Error Boundary crashes, unhandled rejections, and UI checkout failures            |

To experience end-to-end multi-service correlation in OpenSearch Dashboards, execute a deterministic failure scenario
and trace its logs across both services:

1. **Trigger the timeout scenario**: Send a request to trigger `PAYMENT_GATEWAY_TIMEOUT` using the **Traffic
   Generator** REST API:

   ```bash
   curl -s -X POST http://localhost:8081/api/traffic/trigger/PAYMENT_GATEWAY_TIMEOUT
   ```

   The response returns the generated correlation tokens:

   ```json
   {
     "scenario": "PAYMENT_GATEWAY_TIMEOUT",
     "orderId": "ord-7f3b89a2-4c1e-42f0-91a5-8d1e23f0a1b2",
     "customerId": "cust-a91f3c82",
     "finalState": "FAILED",
     "success": true
   }
   ```

   Copy the returned `orderId` value (for example, `ord-7f3b89a2-4c1e-42f0-91a5-8d1e23f0a1b2`).

2. **Open Dashboards and filter by order ID**: Open a browser to `http://localhost:5601`, select **Discover** from the
   side navigation menu, choose the `All Order Logs` saved search (or `ss4o_logs-*` index pattern), and enter the DQL
   predicate:

   ```text
   attributes.order.id: "ord-7f3b89a2-4c1e-42f0-91a5-8d1e23f0a1b2"
   ```

   Click **Refresh** to display the correlated multi-service timeline.

3. **Reconstruct the multi-service timeline**: Trace the chronological sequence of log records spanning both services:
   - `traffic-generator` emits an `INFO` log: `"Order created"` with `attributes.order.state: "CREATED"` and
     `attributes.order.id: "ord-7f3b89a2-4c1e-42f0-91a5-8d1e23f0a1b2"`.
   - `observed-app` receives `POST /orders` and emits an `INFO` log: `"Order created"` with `order.state: "CREATED"`
     and total monetary amount attributes.
   - `traffic-generator` emits an `INFO` log: `"Order reserved"` with `attributes.order.state: "RESERVED"`.
   - `observed-app` receives `POST /orders/{id}/reserve` and emits an `INFO` log: `"Order reserved"` confirming
     inventory allocation.
   - `observed-app` attempts payment processing via simulated gateway (`TIMEOUT_GATEWAY`). After simulated latency
     exceeding 1,500 ms, `PaymentGatewayClient` throws `PaymentGatewayTimeoutException`.
   - `observed-app` logs an `ERROR` event: `"Payment gateway timeout during payment processing"` with
     `attributes.error.type: "GATEWAY_TIMEOUT"`, `attributes.payment.latency_ms: 1512`, and the full Java stack trace
     stored in `exception`.
   - `observed-app` responds with HTTP 504 Gateway Timeout and transitions the **Order** to `FAILED`.
   - `traffic-generator` catches the timeout and logs an `ERROR` event: `"Payment gateway timed out"` with
     `attributes.error.type: "GATEWAY_TIMEOUT"`.
   - `traffic-generator` retrieves the final **Order** via `GET /orders/{id}` and logs an `INFO` event:
     `"Order retrieved"` with `attributes.order.state: "FAILED"`.

The following practical DQL queries against `ss4o_logs-*` isolate recurring operational patterns in Discover:

```text
# Isolate business warnings (no stacktraces) vs. system errors (with stacktraces)
level: "WARN" and attributes.error.type: *
level: "ERROR" and exception: *

# Find slow payments with latency >= 1000 ms
attributes.payment.latency_ms >= 1000

# Inspect a specific Checkout Scenario across all services
attributes.checkout.scenario: "PAYMENT_GATEWAY_TIMEOUT"

# Filter by a specific customer identifier
attributes.customer.id: "cust-a91f3c82"

# Filter out-of-stock rejections
attributes.error.type: "OUT_OF_STOCK" and attributes.inventory.sku: "SKU-OUT-OF-STOCK"

# Filter invalid state transitions
attributes.error.type: "INVALID_STATE_TRANSITION" and attributes.order.attempted_action: "pay"

# Filter buyer cancellations
attributes.cancellation.reason: "BUYER_CANCELLATION"

# Isolate a single HTTP request hop via W3C traceId
traceId: "4bf92f3577b34da6a3ce929d0e0e4736"
```

## Exploring Metrics & Dashboards in OpenSearch

While structured logs explain *why* an individual request failed, aggregated metrics and dashboards reveal system-wide
trends—request throughput, error ratios, tail latency regressions, and resource saturation across services. Effective
metric exploration pairs pre-built overview dashboards for macro health with saved metric searches and DQL predicates
for drilling into specific instruments or attribute dimensions.

A structured metric investigation workflow relies on two views:

1. **Multi-Panel Overview Dashboards**: Combine domain throughput counters, error breakdowns, latency histograms, and
   runtime resource gauges (heap memory, HTTP server latency) on a synchronized time picker to spot correlations
   between traffic spikes, error surges, and saturation.
2. **Saved Metric Searches in Discover**: Filter the underlying metrics index by instrument `name`, `service`, `kind`,
   or bounded attribute keys to inspect individual delta or gauge points alongside raw `value`, `sum`, `count`, and
   `max` fields.

### External Sources & Ecosystem Practice

- [OpenSearch Dashboards Visualize & Dashboard Guide](https://docs.opensearch.org/latest/dashboards/visualize/viz-index/)
  — Building time-series aggregations, bar charts, and multi-panel dashboards over OpenSearch indices.
- [OpenSearch Simple Schema for Observability (SS4O)](https://docs.opensearch.org/latest/observing-your-data/ss4o/)
  — Standard metric document structure (`name`, `kind`, `unit`, `value`, `sum`, `count`, `min`, `max`).

### In Observe-It

OpenSearch bootstrap provisions the `ss4o_metrics-*` **SS4O Metrics Index** pattern, two classic metric saved searches,
ten visualizations, and the `Observe-It Metrics Overview` dashboard inside the `observe-it` **Observability Workspace**
from
[`docker/opensearch/saved-objects.ndjson`](https://github.com/PawelBalcerek/observe-it/blob/main/docker/opensearch/saved-objects.ndjson).
These classic `ss4o_metrics-*` views stay available alongside PromQL exploration in **Explore → Metrics** (covered
below):

| Saved Search           | DQL / Query Filter                | Selected Table Columns                                                                                                                                                                   | Primary Operational Purpose                                |
| :--------------------- | :-------------------------------- | :--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | :--------------------------------------------------------- |
| `All Metrics`          | *(none / match all)*              | `@timestamp`, `service`, `name`, `kind`, `value`, `sum`, `count`, `unit`                                                                                                                 | Browse all runtime and domain metrics across both services |
| `Domain Order Metrics` | `name: orders.* or name: order.*` | `@timestamp`, `service`, `name`, `kind`, `value`, `sum`, `count`, `max`, `attributes.order.state`, `attributes.error.type`, `attributes.inventory.outcome`, `attributes.payment.outcome` | Inspect **Order** counters, histograms, and gauges         |

Open **Dashboards** at `http://localhost:5601` and select `Observe-It Metrics Overview` to view all ten panels side by
side:

- **Traffic Generator panels**: `Traffic Scenarios by Outcome`, `Traffic Scenario Duration (ms)`, and workload gauges in
  `Runtime Gauges KPI` (`traffic.target_rate`, `traffic.workers.active`).
- **Observed App domain panels**: `Order State Transitions`, `Order Errors by Type`, `Order Payment Latency (ms)`, and
  `Inventory Reservations by Outcome`.
- **Runtime, HTTP & Database panels**: `HTTP Server Requests & Latency`, `MongoDB Operation Duration (s)`
  (`db.client.operation.duration` split by `attributes.db.operation.name`), `JVM Memory Used by Service`, and
  `order.repository.size` in `Runtime Gauges KPI`.

To query `ss4o_metrics-*` directly in **Discover**, switch the index pattern to `ss4o_metrics-*` and apply DQL filters:

```text
# Filter all custom domain metrics for a specific service
service: "observed-app" and (name: orders.* or name: order.*)

# Inspect payment gateway timeout histogram points
name: "order.payment.duration" and attributes.payment.outcome: "TIMEOUT"

# Compare scenario execution counts by Checkout Scenario
name: "traffic.scenarios.executed" and attributes.checkout.scenario: "PAYMENT_GATEWAY_TIMEOUT"

# Inspect MongoDB client operation duration histograms by operation
name: "db.client.operation.duration" and attributes.db.system.name: "mongodb"

# Inspect JVM heap usage across services
name: "jvm.memory.used" and attributes.jvm.memory.type: "heap"
```

## Exploring Distributed Traces & Cross-Signal Correlation in OpenSearch

When a metric dashboard reveals a latency spike or elevated `5xx` error rate, distributed traces show *where* time was
spent across service hops, and correlated logs explain *why* a specific operation behaved as it did. Effective
three-signal investigation follows a top-down pivot:

1. **Macro Trace Dashboard**: Inspect overall span volume, service-to-service latency distributions, and error counts by
   operation to spot anomalous routes or workflow steps.
2. **Trace Waterfall in Discover**: Filter by `traceId` (or an entity identifier) and sort by `@timestamp` ascending to
   reconstruct the parent-child hierarchy (`spanId`, `parentSpanId`, `kind`, `durationMs`) across services.
3. **Cross-Signal Pivot**: Use the same `traceId` to jump from a slow or failing span to every log record emitted during
   that trace, and use `entity.id` or `service` to correlate against metrics and logs.

### External Sources & Ecosystem Practice

- [OpenSearch Dashboards Discover & DQL](https://docs.opensearch.org/latest/dashboards/discover/dql/) — Filtering and
  inspecting span documents, nested `events`, and stack traces in OpenSearch Dashboards.
- [OpenSearch Simple Schema for Observability (SS4O)](https://docs.opensearch.org/latest/observing-your-data/ss4o/) —
  Standardized `traceId`, `spanId`, `parentSpanId`, and `service` fields enabling cross-signal correlation across
  `ss4o_traces-*`, `ss4o_logs-*`, and `ss4o_metrics-*`.

### In Observe-It

OpenSearch bootstrap provisions the `ss4o_traces-*` **SS4O Traces Index** pattern, six classic trace saved searches,
eight visualizations, and the `Observe-It Traces Overview` dashboard inside the `observe-it` **Observability
Workspace** from
[`docker/opensearch/saved-objects.ndjson`](https://github.com/PawelBalcerek/observe-it/blob/main/docker/opensearch/saved-objects.ndjson).
These classic `ss4o_traces-*` views complement the interactive trace waterfall, **Traces → Logs** correlation, and **APM
Services / Service Map** views covered in the next section:

| Saved Search               | DQL / Query Filter                                 | Selected Table Columns                                                                                                                                              | Primary Operational Purpose                                                       |
| :------------------------- | :------------------------------------------------- | :------------------------------------------------------------------------------------------------------------------------------------------------------------------ | :-------------------------------------------------------------------------------- |
| `All Trace Spans`          | *(none / match all)*                               | `@timestamp`, `service`, `name`, `kind`, `durationMs`, `status.code`, `traceId`, `spanId`, `parentSpanId`                                                           | Browse all browser, HTTP, domain, and database spans across all three services    |
| `Checkout Scenario Traces` | `name: "checkout.scenario"`                        | `@timestamp`, `service`, `attributes.checkout.scenario`, `attributes.order.id`, `attributes.order.state`, `durationMs`, `traceId`                                   | Find root **Checkout Scenario** spans and copy `traceId` for waterfall queries    |
| `Domain Order Spans`       | `name: order.* or name: payment.process`           | `@timestamp`, `service`, `name`, `kind`, `durationMs`, `attributes.order.id`, `attributes.order.state`, `traceId`                                                   | Inspect **Observed App** domain span latencies and **Order** attributes           |
| `Error & Timeout Spans`    | `status.code: "ERROR" or attributes.error.type: *` | `@timestamp`, `service`, `name`, `status.code`, `attributes.error.type`, `attributes.order.id`, `durationMs`, `traceId`                                             | Separate `504` `ERROR` spans from `4xx` domain rejections (`error.type`)          |
| `MongoDB Client Spans`     | `attributes.db.system.name: "mongodb"`             | `@timestamp`, `name`, `attributes.db.operation.name`, `attributes.db.collection.name`, `attributes.db.query.text`, `durationMs`, `status.code`, `traceId`, `spanId` | Inspect MongoDB `find orders` and `update orders` `CLIENT` spans and queries      |
| `Storefront Trace Spans`   | `service: "storefront"`                            | `@timestamp`, `name`, `kind`, `durationMs`, `status.code`, `attributes.url.path`, `attributes.error.type`, `traceId`, `spanId`                                      | Inspect browser document-load, user-interaction, `fetch`, and checkout spans      |

Open **Dashboards** at `http://localhost:5601` and select `Observe-It Traces Overview` to inspect all eight panels:

- **Summary & breakdown panels**: `Trace Spans KPI` and `Spans by Service & Kind` (`INTERNAL`, `CLIENT`, `SERVER`).
- **Latency panels**: `Scenario Trace Duration (ms)`, `Domain Span Latency by Operation (ms)`,
  `HTTP Server Span Latency by Route (ms)`, `MongoDB Client Span Latency by Operation (ms)`, and
  `Top Operations Latency Table`.
- **Error panel**: `Error Spans by Operation` highlighting `504` timeouts and failing operations.

To reconstruct a **Checkout Scenario** trace waterfall (including MongoDB `CLIENT` spans), inspect span events and
`504` exception stack traces, and pivot across all three SS4O indices in **Discover**, switch between `ss4o_traces-*`,
`ss4o_logs-*`, and `ss4o_metrics-*` with these DQL queries:

```text
# 1. Reconstruct a complete Checkout Scenario waterfall (in ss4o_traces-*, sort @timestamp asc)
#    Inspect traceId, spanId, parentSpanId, service, name, kind, and durationMs
traceId: "324939028ee10e41de54d46e0c7e47d2"

# 2. Inspect MongoDB CLIENT spans and sanitized BSON commands (in ss4o_traces-*)
attributes.db.system.name: "mongodb" and attributes.db.collection.name: "orders"

# 3. Inspect inventory.reservation and order.state.transitioned span events (in ss4o_traces-*)
events.name: "inventory.reservation" or events.name: "order.state.transitioned"

# 4. Inspect 504 PaymentGatewayTimeoutException spans and exception stack traces (in ss4o_traces-*)
status.code: "ERROR" and events.name: "exception"

# 5. Pivot from trace to all correlated logs across both services (switch index pattern to ss4o_logs-*)
traceId: "324939028ee10e41de54d46e0c7e47d2"

# 6. Pivot by Order ID across traces and logs (in ss4o_traces-* or ss4o_logs-*)
attributes.order.id: "2bf1b496-13da-4d08-9169-602d3c58b956"

# 7. Pivot to Order metrics for the same Checkout Scenario (switch index pattern to ss4o_metrics-*)
attributes.checkout.scenario: "PAYMENT_GATEWAY_TIMEOUT" and (name: order.* or name: traffic.*)
```

## Exploring the Observability Workspace (Explore, PromQL & APM)

Modern observability workspaces unify logs, metrics, distributed traces, and Application Performance Monitoring (APM)
inside one workspace instead of forcing operators to stitch together separate query screens manually. When a workspace
pairs a log index, a Prometheus-compatible time-series store, an APM span index, and an aggregated service map index
with declarative cross-signal correlation metadata, incident triage follows a connected drill-down loop:

1. **Service Map & APM RED KPIs**: Start from a live topology graph of caller services, downstream services, and
   synthesized database dependency nodes, overlaid with Rate, Error/Fault, and Duration (RED) metrics derived from
   spans.
2. **Explore Metrics (PromQL)**: Slice cumulative counters, histograms (`rate()`, `increase()`,
   `histogram_quantile()`), and span-derived RED series directly against the time-series store to quantify regressions
   and verify label dimensions.
3. **Explore Traces & One-Click Traces → Logs**: Open an interactive trace waterfall from an anomalous service or
   operation, inspect nested client/database spans, and jump in one click to every correlated log record sharing the
   same `traceId`.
4. **Explore Logs**: Inspect structured log fields and stack traces alongside classic dashboards without switching
   workspaces.

### External Sources & Ecosystem Practice

- [OpenSearch Dashboards Workspaces](https://docs.opensearch.org/latest/dashboards/workspace/workspace/) — Organizing
  telemetry datasets, data connections, and saved objects inside an Observability workspace.
- [OpenSearch Dashboards Observability & APM](https://docs.opensearch.org/latest/observing-your-data/index/) — Exploring
  logs, PromQL metrics, traces, trace-to-log correlations, and APM service maps.
- [Prometheus PromQL Basics](https://prometheus.io/docs/prometheus/latest/querying/basics/) — Instant vectors, range
  selectors, `rate()`, `sum_over_time()`, and `histogram_quantile()` aggregations.

### In Observe-It

Opening `http://localhost:5601` lands in OpenSearch Dashboards, where `bootstrap.sh` pre-provisions the `observe-it`
**Observability Workspace** (`Observe-It`, `use-case-observability`). Select the **Observe-It** workspace from the
landing page or workspace switcher. Inside the workspace, **Explore** (**Logs**, **Metrics**, **Traces**) replaces
classic **Discover** in the left navigation, while **Dashboards** retains `Observe-It Storefront Overview`, `Observe-It
Metrics Overview`, `Observe-It Traces Overview`, and all classic `ss4o_*` saved searches.

1. **Observe-It Storefront Overview Dashboard & Browser Saved Searches**:
   Open **Dashboards → Observe-It Storefront Overview** to inspect all six browser observability panels side by side:
   - `Storefront Core Web Vitals KPI` and `Core Web Vitals Over Time` (`LCP`, `INP`, `CLS`, `FCP`, `TTFB` from
     `ss4o_logs-*`).
   - `Web Vitals Rating Breakdown` (`good`, `needs-improvement`, `poor`).
   - `Storefront Browser Errors Over Time` and `Storefront Browser Errors by Type` (React Error Boundary crashes,
     unhandled rejections, and UI checkout failures).
   - `Storefront Span Latency by Operation (ms)` (`documentLoad`, `click`, `HTTP POST`, `storefront.checkout.start`,
     `storefront.checkout.complete` from `ss4o_traces-*`).

   For raw browser event queries in **Explore → Logs**, open `Storefront Web Vitals` or `Storefront Browser Errors &
   Logs` (or query `ss4o_logs-*` directly):

   ```text
   # Inspect slow INP measurements triggered from /diagnostics
   attributes.browser.web_vital.name: "INP" and attributes.url.path: "/diagnostics"

   # Inspect React Error Boundary render crashes with component stacks
   service: "storefront" and attributes.error.source: "react.error_boundary"
   ```

2. **Explore Logs (`ss4o_logs-*`)**:
   Open **Explore → Logs** with the default `ss4o_logs-*` dataset (bootstrapped with `signalType: "logs"` and
   `schemaMappings` for `traceId`, `spanId`, `message`, and `@timestamp`). Filter by `level`, `service` (`storefront`,
   `observed-app`, or `traffic-generator`), `attributes.checkout.scenario`, or `attributes.order.id` using the same
   field structure covered above.

3. **Explore Metrics (PromQL against the Prometheus Metrics Store)**:
   Open **Explore → Metrics** and select the `observe_it_prometheus` datasource (linked to the workspace via the
   `observe-it-prometheus` `data-connection`) to run live PromQL queries against the **Prometheus Metrics Store** (also
   directly inspectable at `http://localhost:9090`).
   Every OTLP series carries promoted `service_name`, `service_version`, and `deployment_environment_name` labels,
   while Data Prepper's `span_derived` RED metrics expose `service` (including `storefront`, `observed-app`, and
   `traffic-generator`), `operation`, and `namespace="span_derived"`:

   ```text
   # Total Orders created per currency (Observed App OTLP counter)
   orders_created_total{service_name="observed-app", deployment_environment_name="local"}

   # Checkout Scenario executions by scenario and final Order State (Traffic Generator)
   traffic_scenarios_executed_total{service_name="traffic-generator"}

   # HTTP server request rate across both JVM services (excluding /actuator/health)
   sum by (service_name) (rate(http_server_request_duration_seconds_count[5m]))

   # MongoDB client operation rate by operation (excluding hello/isMaster/listDatabases)
   sum by (db_operation_name) (rate(db_client_operation_duration_seconds_count{service_name="observed-app"}[5m]))

   # APM span-derived request, error, and 5xx fault counts over 15 minutes (including storefront)
   sum by (service) (sum_over_time(request{namespace="span_derived"}[15m]))
   sum by (service) (sum_over_time(fault{namespace="span_derived"}[15m]))

   # APM span-derived p95 latency in seconds by service
   histogram_quantile(0.95, sum by (service, le) (sum_over_time(latency_seconds_bucket{namespace="span_derived"}[15m])))
   ```

4. **Explore Traces & One-Click Traces → Logs Correlation**:
   Open **Explore → Traces** and select the `otel-v1-apm-span-*` (**APM Span Index**) dataset. Filter for
   `serviceName: "storefront"` (or click any `storefront.checkout.*` trace) to open the interactive span waterfall
   stitching browser `storefront` spans → `observed-app` HTTP server & domain spans → MongoDB `CLIENT` spans under one
   `traceId`. Because `bootstrap.sh` registers the `trace-to-logs-otel-v1-apm-span` correlation between
   `otel-v1-apm-span` and `ss4o_logs`, the trace detail drawer displays correlated **SS4O Log Index** records from both
   the browser and the backend for that `traceId` in one click.

5. **APM Services & Service Map**:
   Open **APM → Services** and **APM → Application Map** (backed by the `apm-config-observe-it` correlation linking
   **APM Span Index**, **APM Service Map Index** `otel-v2-apm-service-map*`, and `observe-it-prometheus`):
   - The **Service Map** renders both live caller edges—`storefront` → `observed-app` and `traffic-generator` →
     `observed-app`—converging on the synthesized `database` dependency node `mongodb:mongodb` (enabled by
     `dependency_nodes.enabled: true` in Data Prepper), with zero synthetic-runner clutter because the **Browser
     Traffic Generator** is uninstrumented.
   - Trigger a browser timeout (`curl -s -X POST http://localhost:8082/trigger/PAYMENT_GATEWAY_TIMEOUT`) or click
     through `Test Gateway — Timeout` at `http://localhost:3000`, watch the **Fault** KPI
     (`fault{namespace="span_derived"}`) and error traces spike across `storefront` → `observed-app`, and drill from
     the failing operation straight into the span waterfall and correlated `ERROR` logs.
