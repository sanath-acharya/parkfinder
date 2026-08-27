# DESIGN.md — ParkPulse Design Documentation

## 1. Problem Statement

Build a REST API that lets users find available HDB car parks near their location in Singapore, using real data from data.gov.sg.

## 2. Requirements

- Accept user coordinates; return nearby car parks sorted by distance
- Only return car parks with available lots
- Load static car park data (location, address) from data.gov.sg HDB dataset
- Sync live availability from data.gov.sg availability API
- Handle API failures gracefully; preserve last known data; mark stale
- Validate inputs; handle errors consistently
- Runnable with Docker Compose only (no local Java/Maven required)
- Automated tests for coordinate transform, distance, availability handling, search

## 3. Architecture

Clean layered monolith. No microservices, no message brokers, no cache layer.

```
HTTP → Controller → Service → Repository → PostgreSQL
                 ↗
           AvailabilityClient → data.gov.sg API
           CarParkImportService → data.gov.sg Datastore
```

Each layer has one responsibility. Services contain business logic. Controllers handle HTTP. Repositories handle persistence. Clients handle external HTTP.

## 4. Component Responsibilities

| Component | Responsibility |
|---|---|
| `CarParkController` | HTTP, parameter validation, delegate to service |
| `NearbySearchService` | Bounding-box query, Haversine filter, sort, limit |
| `AvailabilitySyncService` | Fetch, reconcile, persist availability; mark stale on failure |
| `CarParkImportService` | Paginated fetch, SVY21→WGS84, upsert, skip malformed |
| `AvailabilityClient` | HTTP with retry/backoff, error classification |
| `Svy21Converter` | SVY21→WGS84 coordinate projection |
| `HaversineDistanceCalculator` | Accurate great-circle distance, bounding box |
| `GlobalExceptionHandler` | Consistent error response format |
| `AvailabilitySyncScheduler` | Cron trigger; delegates to sync service |
| `StartupDataLoader` | Run import + initial sync on startup |

## 5. Data Flow

**Import (startup):**
```
data.gov.sg datastore API (paginated)
→ parse CarParkRecord
→ validate carParkNo, x_coord, y_coord
→ Svy21Converter.toWgs84(x, y)
→ upsert CarPark (insert if new, update if exists)
```

**Availability Sync (every 5 minutes):**
```
data.gov.sg availability API
→ validate response is non-empty
→ for each carparkData:
    - find matching CarPark by carParkNo
    - extract "C" lot type (car lots)
    - upsert CarParkAvailability
    - set lastSuccessfulSyncAt = now, stale = false
→ on failure: mark old records stale, preserve data
```

**Nearby Search:**
```
user lat/lon/radius/limit
→ validate inputs
→ bounding box (DB pre-filter, O(log n) with index)
→ for each candidate: Haversine distance
→ filter: distance ≤ radius AND lotsAvailable > 0
→ sort ascending by distance
→ limit N results
→ return DTOs
```

## 6. Database Design

**`car_park`**
- `car_park_no` (unique): the external identifier matching the availability API's `carpark_number`
- `latitude`, `longitude`: WGS84 converted from SVY21 on import
- Address, type, parking system from HDB dataset
- Index on `(latitude, longitude)` for bounding-box queries

**`car_park_availability`**
- 1:1 with `car_park` (one availability record per car park)
- `lots_available`, `total_lots`, `lot_type`: from live API (C = cars)
- `observed_at`: parsed from `update_datetime` in API response (SGT → UTC)
- `last_successful_sync_at`: when we last got fresh data
- `is_stale`: set to `true` when `last_successful_sync_at` exceeds threshold
- Unique index on `car_park_id` (upsert semantics)

## 7. Coordinate Transformation

The HDB static dataset provides coordinates in **SVY21** (Singapore Transverse Mercator), a local projected coordinate system measured in metres from a Singapore-specific origin.

SVY21 coordinates look like: `x=30314.79, y=31490.49` — NOT latitude/longitude.

Transformation to WGS84 uses the standard closed-form projection inversion (Helmert / Modified Transverse Mercator). The implementation in `Svy21Converter` follows the Survey Department of Singapore's published algorithm.

The converter is:
- Deterministic (same input always produces same output)
- Unit-tested against three known reference points from the actual dataset
- Isolated — no other component does coordinate math
- Input-validated to reject values outside reasonable SVY21 bounds

**Trade-off**: The inverse projection uses a Taylor series approximation. For Singapore's geographic extent, the error is negligible (sub-metre), well within acceptable bounds for car park proximity search.

## 8. Distance Calculation

Haversine formula on WGS84 coordinates. Earth radius = 6,371,000 m (IUGG mean).

**Advantages**: Simple, fast, accurate to ~0.5% for Singapore's scale (≤10km radii).

**Trade-off vs Vincenty**: Haversine assumes a spherical Earth; Vincenty uses the WGS84 ellipsoid and is more accurate. For Singapore's ~50km extent and radii up to 10km, the ~0.5% Haversine error is ≤50m — acceptable for this use case.

**Performance strategy**: A bounding-box pre-filter using a DB index reduces candidates before Java-side Haversine calculation. The bounding box uses a simple approximation (1° lat ≈ 111,320m; 1° lon ≈ 111,320 × cos(lat) m). The bounding box may include corners that exceed the radius; Haversine filters those accurately afterward.

## 9. API Design

Single endpoint: `GET /api/v1/carparks/nearby`

Parameters:
- `latitude`, `longitude`: required; validated to WGS84 range
- `radius`: optional, default 2000m, max 10000m
- `limit`: optional, default 10, max 50

Defaults chosen for mobile use cases (walking distance, screen-friendly result set).

**What data the response includes**: Only fields meaningful to a user finding parking — location, distance, available lots, freshness. Fields like `nightParking`, `freeParking` could be added but were deprioritized in favor of core functionality.

## 10. Availability Synchronisation

The data.gov.sg availability API returns a **complete snapshot** on every request (not deltas). This means:
- All car parks with available lots appear in every response
- On success: upsert all records (update existing, insert new)
- On failure: preserve existing data; do not delete

**Lot type selection**: Each car park may have multiple lot types (C=Car, H=Heavy vehicle, Y=Motorcycle). We prefer the "C" (car) lot type; if absent, fall back to the first available type.

## 11. Failure Handling

| Failure | Behaviour |
|---|---|
| HTTP 429 (rate limit) | Retry with backoff (up to max retries) |
| HTTP 5xx | Retry with backoff |
| HTTP 4xx (other) | No retry; log error; preserve existing data |
| Timeout / connection | Retry with backoff |
| Malformed/empty response | No retry; preserve existing data |
| All retries exhausted | Mark old records stale; log error |

The system never destroys existing availability data due to a failed API call.

## 12. Stale Data Policy

| State | Condition | Response |
|---|---|---|
| Fresh | `last_successful_sync_at` within `stale-after-minutes` | `stale: false` |
| Stale | `last_successful_sync_at` older than threshold OR `is_stale = true` | `stale: true` |
| No data | No availability record for the car park | Car park excluded from results |

The `stale-after-minutes` default is 10 minutes. The API returns stale-marked results rather than hiding them, so users can still find parking while being informed that the count may be outdated.

## 13. Reconciliation Strategy

On the next successful sync after a failure:
- Upsert all received availability records
- Set `is_stale = false`, update `last_successful_sync_at`
- Car parks not seen in the API response retain their previous state (they may have been removed from the API temporarily)

This means: stale records are only cleared by a successful reconciliation, not by a timer. A car park that persistently doesn't appear in the API response will remain stale indefinitely.

## 14. Performance Considerations

- **Bounding-box DB index** on `(latitude, longitude)` reduces candidates from ~2270 to a small set before Java-side Haversine.
- **JOIN FETCH** in the bounding-box query fetches car parks and availability in one SQL query (avoids N+1 for `getAvailability()`).
- **Result limit** prevents unbounded responses. Default 10, max 50.
- At Singapore's ~2270 car parks, even a full table scan is fast. The bounding box index is a sensible future-proofing measure.

## 15. Input Validation

- Latitude: -90 to 90
- Longitude: -180 to 180
- Radius: positive, ≤ configured max (10000m)
- Limit: positive, ≤ configured max (50)
- Missing parameters: 400 with descriptive message
- All validation at controller layer; no validation in service layer

## 16. Error Handling

Centralized via `GlobalExceptionHandler` (`@ControllerAdvice`). All errors return a consistent JSON shape:
```json
{ "timestamp", "status", "error", "message", "path" }
```
No stack traces exposed. Unexpected errors return `500 INTERNAL_ERROR`.

## 17. Testing Strategy

**Unit tests** (no DB, no network):
- `Svy21ConverterTest`: three known coordinate pairs, boundary cases, invalid input
- `HaversineDistanceCalculatorTest`: same-point zero, known distance, sort order, radius filter, bounding box
- `AvailabilityClientTest`: success, null, HTTP 4xx/5xx/429, timeout, recovery after 1 failure
- `NearbySearchServiceTest`: nearby included, far excluded, zero-avail excluded, stale marked, sort order, limit
- `AvailabilitySyncServiceTest`: success upsert, unknown park skipped, API failure preserves data, stale marking, update not duplicate
- `CarParkControllerTest`: valid request, invalid lat/lon/radius/limit, missing params, empty results

**Integration tests** (Testcontainers PostgreSQL):
- `CarParkRepositoryIntegrationTest`: Flyway migration, save/find, duplicate rejection, bounding-box query, JOIN FETCH availability

## 18. Docker Strategy

Multi-stage Dockerfile:
1. `maven:3.9-eclipse-temurin-21` builds the JAR (dependencies cached in a layer)
2. `eclipse-temurin:21-jre-alpine` runs the JAR (smaller image, ~200MB vs ~600MB)

Docker Compose:
- PostgreSQL 16 Alpine with health check
- Redis 7 Alpine with health check (see §23.1/§23.10)
- App waits for both `postgres` and `redis` healthy before starting (`depends_on: condition: service_healthy`)
- All configuration via environment variables (no secrets in image)

## 19. Assumptions

1. The availability API returns a full snapshot (not a delta). Verified from the API: items array contains one element with all carpark_data.
2. We use only "C" (car) lot type for availability. Other types (H=Heavy, Y=Motorcycle) are less relevant for the typical user.
3. The `update_datetime` field in the availability API is in SGT (UTC+8), inferred from the `timestamp` field format and Singapore context. If the assumption is wrong, times will be off by 8 hours (availability data will still be functional; timestamps will be incorrect).
4. Static dataset coordinates are always SVY21. The dataset has never mixed formats.
5. Car parks in the availability API but absent from the static dataset are skipped (no coordinates available for proximity search).

## 20. Trade-offs

| Decision | Alternative | Reason |
|---|---|---|
| Haversine distance | Vincenty | Simpler code; <0.5% error acceptable at Singapore scale |
| Bounding-box pre-filter | PostGIS geography type | No extra extension needed; sufficient for ~2270 parks |
| Store only "C" lot type | Sum all lot types | Most users want car spots; simplifies the data model |
| Preserve stale data | Delete on sync failure | Partial availability > no availability for the user |
| Upsert on every sync | Delta comparison | API is a full snapshot; upsert is safe and simple |
| No caching layer | Redis | ~2270 parks; DB queries are fast at MVP scale — **superseded in §23.1: Redis cache-aside was added in the production-hardening pass to absorb bursty read traffic** |

## 21. Alternatives Considered

- **PostGIS**: Would enable ST_DWithin for accurate geo queries. Rejected as too heavy for this scale (~2270 parks, ≤10km radius).
- **Spring WebClient (reactive)**: Considered for the availability client. Rejected in favor of `RestTemplate` for simplicity — no reactive programming needed here.
- **Multiple lot types in response**: The API provides separate records for C, H, Y lots. Returning all types was considered but rejected to keep the response simple. Can be added later.

## 22. Scalability Considerations

At current scale (~2270 parks), the bounding-box query + Haversine in memory is fast. To scale:
- Add PostGIS for native spatial queries at larger datasets
- Add a cache (Redis) for frequently queried coordinates
- Horizontally scale the API; the database becomes the bottleneck
- Consider a read replica for search queries

---

## Q1: Most Challenging Technical Decision

**Coordinate transformation (SVY21 → WGS84).**

The dataset provides `x_coord` and `y_coord` that look like they might be lat/lng but are actually SVY21 projected coordinates in metres. Using them directly as lat/lng would place every car park in the ocean near the Equator (near (0.38, 103.83)), and proximity search would be completely wrong.

The challenge was: (a) recognizing the coordinate format from context clues (values like `30314.79, 31490.49`), (b) finding and correctly implementing the inverse SVY21 projection, and (c) verifying the output against known reference points. The Helmert projection inversion involves multiple trigonometric series, and a subtle constant error (e.g., wrong origin lat/lon) would silently produce plausible-looking but wrong coordinates.

## Q2: Investigating "Nearby" Results 10km Away

Systematic debugging sequence:

1. **Check input**: Log the raw `latitude`, `longitude` values received. Confirm they are correct WGS84 (e.g., 1.3521, 103.8198 for Singapore). Not SVY21 (which would look like `30000, 31000`).

2. **Check stored coordinates**: Query the `car_park` table for a known address (e.g., `SELECT car_park_no, latitude, longitude FROM car_park WHERE address LIKE '%ALBERT%'`). Verify the values are reasonable WGS84 (lat ~1.30, lon ~103.85). If they look like `30314.79, 31490.49` — the coordinate transform was not applied on import.

3. **Check transformation**: Run `Svy21ConverterTest` manually with the actual x/y from the dataset for that car park. Compare the output to what's stored. Add a known-point test to catch any regression in the conversion formula.

4. **Check distance calculation**: Run `HaversineDistanceCalculatorTest` with the user's coordinates and the stored car park coordinates. Confirm the formula returns the expected distance, not an inflated value due to radians/degrees confusion (a common bug: passing degrees to trig functions expecting radians, or forgetting to `Math.toRadians`).

5. **Check bounding box**: Log the bounding box used for the DB query. Verify it contains the expected car parks. If the bounding box is too wide (due to wrong lat/lon delta calculation), too many candidates are returned.

6. **Check sort order**: Verify results are sorted by `distanceMeters` ascending. If there's a sort bug, close parks may be pushed to the end.

7. **Check dataset reference point**: Cross-check one car park coordinate on onemap.gov.sg. If the map shows it in the right location, the transformation is correct. If not, review the SVY21 projection constants.

8. **Unit test with known points**: Add an end-to-end test: import one car park with known SVY21 coords → search from its converted WGS84 location with radius 10m → expect it in results with distance < 1m.

## Q3: One Improvement With More Time

**Richer availability response with lot type breakdown.** Currently we report only "C" (car) lot totals. The API provides separate totals for heavy vehicles (H) and motorcycles (Y). With more time, I would change the availability model to store all lot types and let the search API optionally filter by type (e.g., `?lotType=C`). This is more accurate for the user (a car park with 0 car lots but 100 motorcycle lots would currently appear as unavailable) and mirrors the actual data more faithfully.

---

## 23. Production Hardening (Phase 2)

The sections above describe the original MVP. This section documents the production-readiness pass: caching, concurrency safety, external-dependency resilience, rate limiting, security headers, observability, multi-instance scheduler safety, and a new lookup endpoint.

### 23.1 Caching (Redis, cache-aside)

`NearbySearchService` reads through `NearbySearchCacheService`, which implements cache-aside against Redis: check cache → on miss, query the DB and populate the cache → return. The cache key is derived from the rounded request parameters (`lat:lon:radius:limit`), so identical nearby-search requests within the TTL window are served from Redis without touching PostgreSQL.

- **TTL is short (30s default)**: availability data is already eventually-consistent and carries its own `observedAt`/`stale` signal, so a short TTL is enough to absorb bursty read traffic (e.g. many users near the same location) without serving meaningfully outdated results.
- **Fail-open on Redis unavailability**: `RedisConfig` uses a fail-fast Lettuce client, but `NearbySearchCacheService` catches Redis exceptions and falls back to querying the database directly, logging a warning. A Redis outage degrades latency, not availability — the API keeps serving correct results, just without the cache.
- **Per-key lock to avoid cache stampede**: concurrent misses for the same key are serialized (in-process `synchronized` per key) so a burst of identical requests during a cold cache doesn't all hit the DB simultaneously.
- **Not cached**: `GET /carparks/{id}` (low traffic per-ID lookups; caching cost isn't justified) and anything write-path related.

### 23.2 Optimistic Locking & Bulk Stale Updates

`CarParkAvailability` now has a `@Version` column (`V2__add_availability_version.sql`). Two scenarios motivated this:
- A manual/future admin sync running concurrently with the scheduled sync could otherwise silently lose one of the two writers' updates (last-write-wins). With `@Version`, the losing writer gets an `ObjectOptimisticLockingFailureException`, which `AvailabilitySyncService` catches per-record, logs, and counts as `conflicted` in `SyncResult` — the rest of the batch still commits.
- Each availability record is updated in its **own `REQUIRES_NEW` transaction** (via `TransactionTemplate`), not one big transaction for the whole sync. This bounds the blast radius of a single conflicting/failing row — one optimistic-lock conflict or DB error doesn't roll back the other ~2000 successful upserts in the same sync cycle.
- **Bulk stale marking** (`markStaleBefore`) is a single `UPDATE ... WHERE last_successful_sync_at < :cutoff` bulk query instead of loading every row into memory and saving one-by-one — necessary once the failure path also needs to touch potentially thousands of rows without O(n) round trips.

### 23.3 External API Resilience (Retry + Circuit Breaker)

`AvailabilityClient` now composes Resilience4j's `Retry` and `CircuitBreaker` **programmatically** (`CircuitBreaker.decorateSupplier(circuitBreaker, Retry.decorateSupplier(retry, supplier))`), not via `@Retry`/`@CircuitBreaker` annotations. Annotations only take effect through a Spring AOP proxy; the programmatic API keeps the client fully unit-testable via direct instantiation and makes the CB-wraps-Retry composition explicit:
- **CircuitBreaker wraps Retry, not the reverse**: the breaker checks its state first. If it's OPEN (the API is known to be down), the call short-circuits immediately with no retries wasted. If CLOSED, `Retry` runs its full backoff sequence, and the breaker only records the *final* outcome of that sequence — not each individual attempt.
- **Retryable vs. non-retryable errors are classified explicitly**: `429`/`5xx`/timeouts are retried (`resilience4j.retry.instances.availabilityApi.retry-exceptions`); other `4xx` errors (e.g. a malformed request) are caught locally, logged, and treated as `Optional.empty()` — **not** counted against the circuit breaker, since a client-side bug shouldn't trip a breaker meant to signal "the external dependency is down."
- Exponential backoff with a multiplier of 2, configurable attempt count via `AVAILABILITY_MAX_RETRIES`/`AVAILABILITY_RETRY_DELAY_MS` (env vars feed the resilience4j config directly — the old ad-hoc retry loop and its dedicated properties fields were removed as dead code once resilience4j owned this).
- A Micrometer `Timer` (`parkpulse.availability.api.duration`, tagged by outcome) wraps every call for observability into external API latency/success rate.

### 23.4 Rate Limiting

`RateLimitFilter` implements an in-memory per-client token bucket (keyed by `X-Forwarded-For`'s first hop, or the socket remote address). This is **deliberately single-instance-scoped**, not a distributed limiter:
- A shared/distributed limiter (Redis-backed, or ideally enforced at an API gateway/load balancer) is the "correct" answer at real scale, but adds real infrastructure and failure-mode complexity (what happens when the limiter store is down — fail open or closed?) that isn't justified for this assignment's traffic profile.
- Each instance still independently protects its own resources (DB connections, the external API's own rate limits) from a single bad client or bug, which is the actual goal here — see §24 for how this evolves under real multi-instance load.
- Idle buckets are evicted every 5 minutes (10-minute idle threshold) to bound memory growth from IP churn.
- Configurable via `RATE_LIMIT_ENABLED`/`RATE_LIMIT_CAPACITY`/`RATE_LIMIT_REFILL_TOKENS`/`RATE_LIMIT_REFILL_PERIOD_SECONDS`; returns `429` with `Retry-After` and `X-RateLimit-*` headers.

### 23.5 Security Hardening

This remains a read-only, public-data API with no user accounts or sensitive data, so a full authentication/authorization layer (OAuth2, API keys) was judged out of scope for this assignment relative to its cost — see §24 for how this would be added if the API gained write endpoints or a billing model. What was implemented as the highest-value, lowest-cost hardening:
- `SecurityHeadersFilter` sets `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, `Permissions-Policy: geolocation=(), camera=(), microphone=()`.
- No stack traces are ever returned to clients (`GlobalExceptionHandler` already enforced this in the MVP).
- Rate limiting (§23.4) is itself a security control against abuse/DoS, not just a fairness mechanism.

### 23.6 Observability

- **Correlation IDs**: `CorrelationIdFilter` (runs first) assigns/reuses an `X-Correlation-Id`, stores it in SLF4J MDC, and echoes it on the response. Every subsequent filter, controller, and log line for that request/thread includes it — `logging.pattern.console`/`file` embed `%X{correlationId}`.
- **Structured access logs**: `RequestLoggingFilter` logs one line per request (method, path, status, duration) and records a Micrometer `Timer` (`parkpulse.http.request.duration`, tagged by method/path/status). It wraps every other filter so it captures the true final status — including requests rejected by rate limiting further down the chain.
- **Metrics**: Micrometer + `micrometer-registry-prometheus` expose `/actuator/prometheus`. Key custom metrics: cache hit/miss counters, `parkpulse.availability.api.duration` (external API latency by outcome), `parkpulse.ratelimit.rejected`, `parkpulse.http.request.duration`.
- **Filter order** (lowest `@Order` = outermost): `CorrelationIdFilter`(1) → `RequestLoggingFilter`(2) → `SecurityHeadersFilter`(3) → `RateLimitFilter`(4).

### 23.7 Health Checks (Liveness vs. Readiness)

`management.endpoint.health.probes.enabled=true` splits `/actuator/health` into `/actuator/health/liveness` and `/actuator/health/readiness`, matching Kubernetes' liveness/readiness distinction even though this deployment target is Docker Compose, not k8s:
- **Liveness** answers "is the process healthy enough to keep running, or should it be restarted?" — it does not depend on Redis/DB reachability, since a transient DB blip shouldn't cause an orchestrator to kill and restart an otherwise-healthy process.
- **Readiness** answers "should traffic be routed to this instance right now?" — includes DB and Redis health, since an instance that can't reach its dependencies shouldn't receive traffic even if the JVM itself is fine.
- Redis is included in the readiness group but the app is designed to keep serving (§23.1's fail-open cache) if Redis alone is down — the health signal is informational for ops, not a hard dependency the app crashes on.

### 23.8 Scheduler Multi-Instance Safety (ShedLock)

`AvailabilitySyncScheduler.syncAvailability()` is annotated `@SchedulerLock(name = "availabilitySync", lockAtLeastFor = "PT10S", lockAtMostFor = "PT4M")`, backed by `shedlock-provider-jdbc-template` against a new `shedlock` table (`V3__add_shedlock_table.sql`) in the existing PostgreSQL database.
- **Why a DB-backed lock over a dedicated coordination service (e.g. ZooKeeper/etcd)**: the app already depends on PostgreSQL; adding a lock table there is zero new infrastructure, versus standing up a new coordination service purely for one scheduled job's mutual exclusion.
- **`usingDbTime()`**: the lock's expiry is computed using the database's clock rather than each app instance's local clock, avoiding false-positive/false-negative lock expiry from clock skew between instances.
- **`lockAtMostFor` (4 min) is intentionally shorter than the 5-minute cron interval**: if an instance crashes mid-sync while holding the lock, the lock releases before the next scheduled tick, so a crash never permanently wedges the sync.
- This scales to N app instances safely; only one instance's scheduled trigger actually executes the sync per interval, and the others are safely skipped (visible in logs as "lock not acquired").

### 23.9 New Endpoint: GET /api/v1/carparks/{carParkId}

Added `CarParkDetailService` (kept separate from `NearbySearchService` for single-responsibility: no distance math, no cache-aside, and different inclusion rules — a car park with no/stale availability is still returned, since this is a direct lookup rather than a "show me what's usable nearby" search) and `CarParkNotFoundException` → `404 CAR_PARK_NOT_FOUND`.

### 23.10 Docker Updates

`docker-compose.yml` adds a `redis:7-alpine` service with a healthcheck; `app` now depends on both `postgres` and `redis` being healthy before starting. New environment variables for cache and rate-limit configuration (see README.md). No `Dockerfile` changes were needed — Redis runs as its own container, not embedded in the app image.

### 23.11 Known Pre-Existing Issue (Not Introduced by This Work)

`CarParkRepositoryIntegrationTest.findWithinBoundingBox_fetchesAvailabilityInJoin` fails intermittently due to Hibernate's first-level-cache (identity map) behavior: when the test's own `save()` calls have already loaded a `CarPark` into the persistence context within the same transaction, a subsequent `JOIN FETCH` query returns the already-managed (stale) entity instead of the freshly-joined one. This was verified to reproduce identically on `main` before any of this session's changes (via `git stash`), so it is a pre-existing test-isolation bug, not a regression. Left unfixed per this project's scope rules (don't fix pre-existing unrelated issues); the correct fix is likely `entityManager.clear()`/a fresh transaction boundary between the test's setup writes and its assertion query.

### 23.12 Deliberately Deprioritized in This Pass

- **Distributed rate limiting**: single-instance token buckets (§23.4) instead of a Redis-backed or gateway-level limiter.
- **Full AuthN/AuthZ**: no OAuth2/API keys (§23.5) — not justified for a read-only public-data API within this assignment's scope.
- **Cache invalidation on write**: the sync path doesn't proactively invalidate/refresh Redis entries after writing new availability; the short TTL (30s) makes this an acceptable trade rather than adding cache-invalidation complexity to the sync path.
- **Distributed tracing** (e.g. OpenTelemetry spans across services): correlation IDs + structured logs give enough cross-request traceability for a single-service monolith; full tracing infrastructure isn't justified until there are multiple services to trace across.

## 24. Architecture Evolution (Beyond This Assignment's Scope)

How this design would change under conditions well beyond the current scale, for reference:

| Trigger | What changes | Why |
|---|---|---|
| 10x–100x read traffic | Move rate limiting to an API gateway/CDN edge; make the Redis cache a shared cluster (not per-instance-agnostic, which it already is, but sized/HA'd); add a read replica for PostgreSQL | Spreads load off both the app tier and the primary DB before either becomes the bottleneck |
| Multiple app instances behind a load balancer | Already safe today: ShedLock (§23.8) prevents duplicate scheduled syncs; Redis cache is already shared, not per-instance; rate limiting (§23.4) is the one component that becomes purely "per-instance fair share" rather than a global limit | The design was built with horizontal scale-out in mind from this pass onward |
| Need for write endpoints (reservations, admin overrides) | Add real AuthN/AuthZ (OAuth2/API keys), request signing, audit logging | A read-only API's risk profile is fundamentally different from one that mutates state |
| Need for sub-second freshness at very high write volume | Move from polling-based sync to a push/webhook or streaming model from the data source, if the upstream API supports it | Polling every 5 minutes is a reasonable trade at current scale but doesn't scale to real-time requirements |
| Global (multi-region) deployment | Region-local read replicas/caches with a single region of truth for writes (there's only one writer — the sync job — today, so this is a natural fit) | Latency for geographically distant users; the sync job itself doesn't need to be multi-region since it's not user-facing |
| True 99.99%+ availability requirement | Multi-AZ Postgres with automated failover, Redis Sentinel/Cluster instead of a single instance, blue/green or canary deploys instead of the current single-image rolling restart | Single points of failure (one Postgres, one Redis) are acceptable at this assignment's scope but not at that SLA |

These are explicitly **not implemented** — documented here as the reasoned next steps rather than built preemptively, per the assignment's own guidance to avoid over-engineering beyond the actual requirements.

## Deprioritised Items

- Filtering by lot type in search API (documented above)
- Pagination of search results (limit is a simpler UX for proximity search)
- Admin endpoint to manually trigger sync (`POST /api/v1/sync`) — useful for ops but not required
- Historical availability tracking (only current availability stored)
- Distributed rate limiting, full AuthN/AuthZ, proactive cache invalidation, distributed tracing — see §23.12 for the production-hardening pass's specific deprioritizations and rationale
