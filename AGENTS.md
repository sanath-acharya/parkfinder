# AGENTS.md — ParkPulse Coding Rules

This file provides project-specific rules and context for AI coding agents (GitHub Copilot, etc.).

## Technology

- Java 21
- Spring Boot 3.3
- Maven
- PostgreSQL + Flyway
- JUnit 5 + Mockito + Testcontainers

## Architecture

Clean layered architecture:

```
controller → service → repository → entity
client ← service (external data)
util (coordinate transform, distance)
```

## Strict Rules

**Dependency injection:**
- Always use constructor injection.
- Fields must be `final`.
- No `@Autowired` on fields.

**API design:**
- Do NOT expose JPA entities through REST APIs.
- Use DTOs (records preferred) for all request/response shapes.
- Do NOT expose stack traces in error responses.

**External APIs:**
- Do NOT assume external API behavior. Verify it by inspecting the real response.
- Do NOT hard-code assumptions about the availability API format.
- Do NOT fabricate API responses in production code.

**Exceptions:**
- Do NOT silently swallow exceptions.
- Log at WARN or ERROR when catching exceptions, including the message.
- Use `@ControllerAdvice` for centralized error handling.

**Testing:**
- Do NOT generate implementation without tests for important business logic.
- Unit tests: use Mockito mocks for all external dependencies.
- Integration tests: use Testcontainers for PostgreSQL.
- Tests must prove behavior, not just exist for coverage.

**Code style:**
- Keep classes small and focused (single responsibility).
- No magic numbers — use named constants or configuration.
- No TODO placeholders in production code.
- Use meaningful names (no abbreviations unless universally understood).
- Prefer Java records for immutable DTOs.
- Use structured logging (SLF4J). No `System.out.println`.

**Security:**
- Do NOT commit secrets or credentials.
- Do NOT use `String.format` or concatenation to build SQL queries.
- Use JPA parameterized queries.

**Dependencies:**
- Do NOT add infrastructure components (Kafka, Redis, Elasticsearch, etc.) unless absolutely required.
- Keep the solution a clean modular monolith.

## Coordinate System

The static HDB dataset uses **SVY21** coordinates (x_coord, y_coord in metres), NOT WGS84.
All SVY21 coordinates MUST be converted to WGS84 (lat/lng) before storage or distance calculation.
The `Svy21Converter` class handles this — use it for all coordinate transformation.

## Distance Calculation

Use Haversine formula via `HaversineDistanceCalculator`.
Do NOT use Euclidean distance on lat/lng.
Distance is always in metres.

## Stale Data

Availability data is considered stale if `lastSuccessfulSyncAt` is older than the configured `stale-after-minutes` threshold.
The system MUST NOT destroy existing availability data when an API call fails.
Mark as stale, preserve, reconcile on next success.
