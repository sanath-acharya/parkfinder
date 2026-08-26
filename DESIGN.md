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
- App waits for `postgres` healthy before starting (`depends_on: condition: service_healthy`)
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
| No caching layer | Redis | ~2270 parks; DB queries are fast; adds no value at this scale |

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

## Deprioritised Items

- Filtering by lot type in search API (documented above)
- Pagination of search results (limit is a simpler UX for proximity search)
- Admin endpoint to manually trigger sync (`POST /api/v1/sync`) — useful for ops but not required
- Historical availability tracking (only current availability stored)
