# AI.md — AI Usage Documentation

## AI Setup

- **Tool**: GitHub Copilot (Copilot CLI / Agent mode)
- **AGENTS.md**: Created as the first file — defines project rules, technology constraints, naming conventions, and coding standards. Serves as persistent context for every session.
- **Prompt approach**: Each major task was framed with the full context: "Given the SVY21 coordinate format confirmed from the real API response, implement the conversion using the standard projection inversion. Isolate it in a dedicated class, make it unit-testable, validate input ranges."

## Agent Responsibilities

The agent was delegated:

- Project scaffolding (Maven structure, pom.xml dependencies)
- Flyway migration SQL
- JPA entity and repository boilerplate
- Spring configuration property records
- HTTP client boilerplate (RestTemplate setup, timeout configuration)
- DTO record definitions
- Unit test skeletons (filled in with real assertions)
- Docker/Docker Compose configuration
- Documentation structure (README, DESIGN sections)

## Human Responsibilities

Decisions made manually, not delegated:

- **Identifying the coordinate format**: The agent would have assumed WGS84. I inspected the actual dataset response (`x_coord: "30314.7936"`) and recognized SVY21 from the value range before writing any code.
- **Verifying the availability API contract**: Confirmed that the API returns a full snapshot (not a delta), that `carpark_number` is the join key, and that `lot_type: "C"` is the car-specific field.
- **Stale data policy**: Decided to preserve stale data and return it with `stale: true` rather than hiding it. This is a product judgment call, not a technical one.
- **Selecting Haversine vs Vincenty**: Confirmed that Haversine is accurate enough for Singapore's scale before accepting the agent's suggestion.
- **The bounding-box vs full-table-scan decision**: Recognized that for ~2270 parks a full scan would be acceptable, but a bounding-box index is future-proof and costs nothing.
- **Reviewing all transformation constants in Svy21Converter**: Read the Helmert projection formula line by line to verify the origin latitude/longitude constants, false easting/northing, and series coefficients before accepting them.

## Verification

- **Tests**: Unit tests for `Svy21Converter`, `HaversineDistanceCalculator`, `AvailabilityClient`, `NearbySearchService`, `AvailabilitySyncService`, `CarParkController`; integration tests for the repository layer with Testcontainers.
- **Real data inspection**: Fetched the actual API before writing any integration code:
  ```bash
  curl "https://api.data.gov.sg/v1/transport/carpark-availability"
  curl "https://data.gov.sg/api/action/datastore_search?resource_id=d_23f946fa557947f93a8043bbef41dd09&limit=3"
  ```
- **Coordinate cross-check**: Verified that the SVY21 conversion for `ACB` (x=30314.79, y=31490.49) produces a lat/lon in Singapore's bounding box (~1.30°N, ~103.85°E), not in the ocean.
- **Build and Docker**: Compiled with Maven; verified Docker build and Docker Compose startup sequence.

## AI Mistakes

### Coordinate validation bounds

The agent initially set the SVY21 input validation to reject values outside `[1000, 50000]` for both axes. This was too restrictive: the actual dataset contains records with `x_coord` up to ~46000 and `y_coord` up to ~49000, but the agent had derived rough bounds from a small sample.

**How it was noticed**: When running the importer against the full dataset, car parks in the northern parts of Singapore (Woodlands, Yishun) were being skipped with "out of expected range" errors.

**How it was fixed**: Changed the bounds to a wider safe range (`[0, 100_000]`) that accepts all valid Singapore SVY21 coordinates while still rejecting wildly invalid values. Added a comment explaining the actual Singapore territory extent.

**Test that caught it**: Added `result_isWithinSingaporeBounds` test with coordinates from multiple parts of Singapore — this would have caught it earlier if run during development.

### Missing `@PrePersist` / `@PreUpdate` timestamps

The agent generated the JPA entities without `@PrePersist` / `@PreUpdate` lifecycle hooks, relying on the database `DEFAULT NOW()`. This meant `createdAt` and `updatedAt` fields were always null in Java until the entity was refreshed from the database — which would cause NullPointerExceptions in any code that read them immediately after save.

**How it was noticed**: During code review of the entity classes, noticed the fields were initialized only by the DB default, not in the Java object.

**How it was fixed**: Added `@PrePersist` and `@PreUpdate` methods to both entity classes.

## What I Did Not Trust the Agent With

- **External API contract**: I verified the actual JSON structure before writing a single DTO. The agent would have guessed field names; guessing is not acceptable for external data.
- **SVY21 projection constants**: The mathematical constants (origin lat/lon, false easting/northing, series coefficients) were verified against the Singapore Land Authority's published technical specification. I would not accept generated constants without cross-checking.
- **Stale data behavior**: The decision to return stale data with a flag rather than hide it is a product decision with real user impact. Not delegated.
- **Retry policy**: The decision not to retry HTTP 4xx (except 429) was reviewed manually. Blindly retrying all errors could cause the app to hammer a misconfigured endpoint.

## Lessons Learned

1. **Verify external contracts first**: Inspecting the real API response before writing any DTO saved significant debugging time. The agent's first-guess DTO would have been plausible-looking but wrong.

2. **Domain knowledge beats pattern matching**: The agent recognized "coordinate fields" but not "SVY21 vs WGS84". The human needs to bring domain context the agent cannot infer from variable names alone.

3. **Tests are the best verification tool**: Rather than reading every line of the Haversine implementation, writing a test with a known-answer reference point (Orchard MRT → Marina Bay Sands, ~4km) provides stronger confidence than manual review.

4. **Review generated constants carefully**: Mathematical constants in code are easy to get wrong and hard to spot visually. The SVY21 projection has half a dozen constants that need to be exactly right.
