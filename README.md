# ParkPulse

Find available parking near your location in Singapore.

## Overview

ParkPulse is a Spring Boot REST API that helps users find available HDB car parks near them in Singapore. It combines a static dataset of car park locations with live availability data from data.gov.sg.

## Features

- **Nearby search**: Find available car parks within a configurable radius of any coordinate
- **Car park detail lookup**: Fetch a single car park's location and latest availability by ID
- **Live availability**: Regularly syncs with data.gov.sg to show current lot availability
- **Stale data handling**: Clearly marks when availability data is older than the freshness threshold
- **Resilient**: Retry with exponential backoff + circuit breaker around the external availability API; degrades gracefully when it is slow, down, or rate-limiting
- **Cached reads**: Redis-backed cache-aside for the nearby-search hot path, with automatic fallback to the database if Redis is unavailable
- **Rate limited**: Per-client token-bucket limiting protects the API and its dependencies from abuse
- **Secure by default**: Baseline security response headers (no stack traces ever leak to clients)
- **Observable**: Correlation IDs on every request/log line, structured access logs, Micrometer/Prometheus metrics, liveness/readiness health probes
- **Multi-instance safe**: The availability-sync scheduler uses a DB-backed distributed lock (ShedLock) so multiple app instances never sync concurrently
- **Input validation**: Validates all parameters with descriptive error messages

## Architecture

```
HTTP Request
    ↓
[CorrelationIdFilter → RequestLoggingFilter → SecurityHeadersFilter → RateLimitFilter]
    ↓
CarParkController
    ↓
NearbySearchService ──→ NearbySearchCacheService (Redis cache-aside)
    ↓
CarParkRepository (bounding-box pre-filter)
    ↓
HaversineDistanceCalculator (accurate distance + radius filter)
    ↓
Response (sorted by distance, availability included)

GET /api/v1/carparks/{carParkId}:
CarParkController → CarParkDetailService → CarParkRepository

Scheduled (every 5 minutes, ShedLock-guarded so only one instance runs it):
AvailabilitySyncScheduler → AvailabilitySyncService → AvailabilityClient (retry + circuit breaker) → data.gov.sg

On Startup:
StartupDataLoader → CarParkImportService → data.gov.sg (static dataset)
                  → AvailabilitySyncService → data.gov.sg (live availability)
```

See [DESIGN.md](DESIGN.md) for full design documentation.

## Technology Stack

- Java 21
- Spring Boot 3.3
- PostgreSQL 16
- Redis 7 (cache-aside for nearby search)
- Resilience4j (retry + circuit breaker for the external availability API)
- ShedLock (distributed scheduler lock, backed by PostgreSQL)
- Micrometer + Prometheus registry (metrics)
- Flyway (database migrations)
- Maven
- Docker / Docker Compose

## Prerequisites

Only **Docker** and **Docker Compose** are required to run ParkPulse. No Java, Maven, or PostgreSQL installation needed.

## Running

```bash
docker compose up --build
```

The application will:
1. Start PostgreSQL and Redis
2. Run Flyway migrations
3. Import ~2270 car parks from data.gov.sg
4. Sync live availability from the API
5. Be ready to serve requests at http://localhost:8080

First startup takes ~60–90 seconds due to data import.

## API

### GET /api/v1/carparks/nearby

Find available car parks near a coordinate.

**Parameters**

| Parameter | Type   | Required | Default | Constraints         | Description                          |
|-----------|--------|----------|---------|---------------------|--------------------------------------|
| latitude  | double | Yes      | —       | -90 to 90           | WGS84 latitude of user               |
| longitude | double | Yes      | —       | -180 to 180         | WGS84 longitude of user              |
| radius    | double | No       | 2000    | 0 < r ≤ 10000       | Search radius in metres              |
| limit     | int    | No       | 10      | 0 < n ≤ 50          | Maximum number of results to return  |

**Example request**
```
GET /api/v1/carparks/nearby?latitude=1.3521&longitude=103.8198&radius=1000&limit=5
```

**Example response**
```json
{
  "results": [
    {
      "carParkId": "HE12",
      "address": "BLK 5 JALAN BESAR",
      "latitude": 1.3022,
      "longitude": 103.8536,
      "distanceMeters": 125.4,
      "availableLots": 31,
      "totalLots": 105,
      "lotType": "C",
      "availabilityObservedAt": "2026-08-26T15:22:06Z",
      "stale": false
    }
  ]
}
```

**Error response**
```json
{
  "timestamp": "2026-08-26T15:22:06.123Z",
  "status": 400,
  "error": "INVALID_REQUEST",
  "message": "latitude must be between -90 and 90",
  "path": "/api/v1/carparks/nearby"
}
```

### GET /api/v1/carparks/{carParkId}

Look up a single car park by its ID, including its latest known availability if any has ever been synced.

**Example request**
```
GET /api/v1/carparks/HE12
```

**Example response**
```json
{
  "carParkId": "HE12",
  "address": "BLK 5 JALAN BESAR",
  "latitude": 1.3022,
  "longitude": 103.8536,
  "availableLots": 31,
  "totalLots": 105,
  "lotType": "C",
  "availabilityObservedAt": "2026-08-26T15:22:06Z",
  "stale": false
}
```

Unlike `/nearby`, a car park with no availability data yet (or currently stale) is still returned — the `availableLots`/`totalLots`/`lotType`/`availabilityObservedAt`/`stale` fields are simply `null`. Returns `404 CAR_PARK_NOT_FOUND` if the ID doesn't exist.

### GET /actuator/health

Returns application health status. `/actuator/health/liveness` and `/actuator/health/readiness` expose the split liveness/readiness probes used for container orchestration (see DESIGN.md §"Health Checks").

### Response headers on every request

| Header | Purpose |
|---|---|
| `X-Correlation-Id` | Echoes (or generates) a per-request correlation ID; include it when reporting issues |
| `X-Content-Type-Options`, `X-Frame-Options`, `Referrer-Policy`, `Permissions-Policy` | Baseline security headers |
| `X-RateLimit-Limit`, `X-RateLimit-Remaining` | Current rate-limit bucket state for the caller |

A client exceeding the rate limit receives `429 RATE_LIMIT_EXCEEDED` with a `Retry-After` header.

## Data Sources

- **Car park locations**: [HDB Car Park Information](https://beta.data.gov.sg/datasets/d_23f946fa557947f93a8043bbef41dd09/view) — ~2270 HDB car parks with SVY21 coordinates, converted to WGS84 on import
- **Live availability**: [Car Park Availability API](https://api.data.gov.sg/v1/transport/carpark-availability) — real-time lots available per car park

## Configuration

Environment variables (with defaults):

| Variable                     | Default                                              | Description                        |
|------------------------------|------------------------------------------------------|------------------------------------|
| `DB_URL`                     | `jdbc:postgresql://localhost:5432/parkpulse`         | PostgreSQL JDBC URL                |
| `DB_USERNAME`                | `parkpulse`                                          | Database username                  |
| `DB_PASSWORD`                | `parkpulse`                                          | Database password                  |
| `AVAILABILITY_API_URL`       | `https://api.data.gov.sg/v1/transport/carpark-availability` | Availability API endpoint |
| `AVAILABILITY_CONNECT_TIMEOUT` | `5`                                                | Connect timeout (seconds)          |
| `AVAILABILITY_READ_TIMEOUT`  | `15`                                                 | Read timeout (seconds)             |
| `AVAILABILITY_MAX_RETRIES`   | `3`                                                  | Max retry attempts on transient errors |
| `AVAILABILITY_RETRY_DELAY_MS` | `1000`                                              | Base delay between retries (ms)    |
| `AVAILABILITY_STALE_AFTER_MINUTES` | `10`                                           | Minutes before availability is stale |
| `AVAILABILITY_SYNC_CRON`     | `0 */5 * * * *`                                      | Sync schedule (cron expression)    |
| `SEARCH_MAX_RADIUS`          | `10000`                                              | Maximum allowed search radius (m)  |
| `SEARCH_MAX_RESULTS`         | `50`                                                 | Maximum allowed results            |
| `SEARCH_DEFAULT_RADIUS`      | `2000`                                               | Default search radius (m)          |
| `SEARCH_DEFAULT_LIMIT`       | `10`                                                 | Default result limit               |
| `REDIS_HOST`                 | `localhost`                                          | Redis host for nearby-search cache  |
| `REDIS_PORT`                 | `6379`                                               | Redis port                          |
| `REDIS_PASSWORD`              | *(empty)*                                            | Redis password, if required         |
| `CACHE_ENABLED`               | `true`                                                | Enable Redis cache-aside for nearby search |
| `CACHE_TTL_SECONDS`           | `30`                                                  | Cache entry time-to-live (seconds) |
| `RATE_LIMIT_ENABLED`          | `true`                                                | Enable the per-client token-bucket rate limiter |
| `RATE_LIMIT_CAPACITY`         | `60`                                                  | Token bucket capacity (max burst)  |
| `RATE_LIMIT_REFILL_TOKENS`    | `60`                                                  | Tokens added per refill period     |
| `RATE_LIMIT_REFILL_PERIOD_SECONDS` | `60`                                             | Refill period (seconds)            |

## Data Synchronisation

**Static import** runs once at startup, importing all HDB car park records. Subsequent startups upsert (update if changed, insert if new) — fully idempotent.

**Live availability** is fetched from data.gov.sg every 5 minutes (configurable). The API returns a complete snapshot; all records are upserted.

**Stale data**: If a sync fails, existing availability is preserved and marked stale after the `staleAfterMinutes` threshold. Results with stale availability are still returned (with `stale: true`) so users know the data may be outdated. When the next successful sync occurs, records are reconciled and marked fresh.

## Testing

Run unit and integration tests (requires Docker for Testcontainers):

```bash
# With Maven installed:
mvn test

# Without Maven (via Docker):
docker run --rm -v "$(pwd)":/workspace -w /workspace \
  -v /var/run/docker.sock:/var/run/docker.sock \
  maven:3.9-eclipse-temurin-21 mvn test
```

## Project Structure

```
src/main/java/com/parkpulse/
├── ParkPulseApplication.java    # Spring Boot entry point
├── client/                      # HTTP clients for external APIs (retry + circuit breaker)
├── config/                      # Configuration properties and beans (Redis, ShedLock, etc.)
├── controller/                  # REST controllers
├── dto/                         # API request/response DTOs
├── entity/                      # JPA entities
├── exception/                   # Exception types and global handler
├── external/                    # External API DTO types
├── filter/                      # Servlet filters: correlation ID, access logging, security headers, rate limiting
├── repository/                  # Spring Data JPA repositories
├── scheduler/                   # Scheduled jobs (ShedLock-guarded)
├── service/                     # Business logic
└── util/                        # Coordinate transform, distance calc

src/main/resources/
├── application.yml              # Application configuration
└── db/migration/                # Flyway SQL migrations
```

## Design Decisions

See [DESIGN.md](DESIGN.md) for detailed design reasoning, trade-offs, and architecture decisions.
