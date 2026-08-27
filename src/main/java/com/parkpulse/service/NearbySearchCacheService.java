package com.parkpulse.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.parkpulse.config.ParkPulseProperties;
import com.parkpulse.dto.NearbyCarParkDto;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cache-aside wrapper around the nearby-search read path.
 *
 * <pre>
 * Request
 *   |
 *   v
 * Cache -- HIT --> return cached response
 *   |
 *  MISS
 *   |
 *   v
 * PostgreSQL --> cache result --> Response
 * </pre>
 *
 * Design notes:
 * - The cache key is deterministic: it is derived from latitude/longitude (rounded to
 *   ~11m precision), radius, and limit, so repeated requests for "the same place" hit
 *   the cache even with tiny floating point differences.
 * - TTL is configurable ({@code parkpulse.carpark.cache.ttl-seconds}) and deliberately
 *   short: availability data is eventually consistent and already carries its own
 *   staleness signal, the cache must never be mistaken for a source of truth.
 * - Redis is never allowed to make the API unavailable. Every Redis operation is
 *   wrapped in try/catch; a failure is logged and treated as a cache miss (read) or
 *   a no-op (write), and the caller always falls back to PostgreSQL.
 * - A best-effort, single-instance stampede guard uses one lock object per cache key
 *   so concurrent requests for the identical key within this instance coalesce onto a
 *   single DB query rather than all missing the cache at once. This does not prevent
 *   a stampede across multiple application instances; see DESIGN.md for why a
 *   distributed lock was judged unnecessary complexity for this read-only, idempotent
 *   query at the current scale.
 */
@Component
public class NearbySearchCacheService {

    private static final Logger log = LoggerFactory.getLogger(NearbySearchCacheService.class);
    private static final String CACHE_PREFIX = "parkpulse:nearby:";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final ParkPulseProperties properties;
    private final Counter cacheHits;
    private final Counter cacheMisses;
    private final Counter cacheErrors;
    private final ConcurrentHashMap<String, Object> keyLocks = new ConcurrentHashMap<>();

    public NearbySearchCacheService(StringRedisTemplate redisTemplate,
                                     ObjectMapper objectMapper,
                                     ParkPulseProperties properties,
                                     MeterRegistry meterRegistry) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.cacheHits = Counter.builder("parkpulse.cache.result")
                .tag("cache", "nearby-search").tag("result", "hit").register(meterRegistry);
        this.cacheMisses = Counter.builder("parkpulse.cache.result")
                .tag("cache", "nearby-search").tag("result", "miss").register(meterRegistry);
        this.cacheErrors = Counter.builder("parkpulse.cache.result")
                .tag("cache", "nearby-search").tag("result", "error").register(meterRegistry);
    }

    /**
     * Deterministic cache key. Coordinates are rounded to 4 decimal places
     * (~11 metres at the equator) so near-identical requests share a cache entry.
     */
    public String buildKey(double latitude, double longitude, double radiusMeters, int limit) {
        return CACHE_PREFIX + String.format(Locale.ROOT, "%.4f:%.4f:%.0f:%d",
                latitude, longitude, radiusMeters, limit);
    }

    /** Returns the lock object used to coalesce concurrent misses for the same key. */
    public Object lockFor(String key) {
        return keyLocks.computeIfAbsent(key, k -> new Object());
    }

    public Optional<List<NearbyCarParkDto>> get(String key) {
        if (!properties.cache().enabled()) {
            return Optional.empty();
        }
        try {
            String json = redisTemplate.opsForValue().get(key);
            if (json == null) {
                cacheMisses.increment();
                log.debug("Cache miss for key {}", key);
                return Optional.empty();
            }
            cacheHits.increment();
            log.debug("Cache hit for key {}", key);
            List<NearbyCarParkDto> value = objectMapper.readValue(json, new TypeReference<>() {});
            return Optional.of(value);
        } catch (DataAccessException e) {
            cacheErrors.increment();
            log.warn("Redis unavailable on GET, falling back to database: {}", e.getMessage());
            return Optional.empty();
        } catch (Exception e) {
            cacheErrors.increment();
            log.warn("Failed to deserialize cached value for key {}, treating as miss: {}", key, e.getMessage());
            return Optional.empty();
        }
    }

    public void put(String key, List<NearbyCarParkDto> value) {
        if (!properties.cache().enabled()) {
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(value);
            redisTemplate.opsForValue().set(key, json, Duration.ofSeconds(properties.cache().ttlSeconds()));
        } catch (DataAccessException e) {
            cacheErrors.increment();
            log.warn("Redis unavailable on PUT, response served but not cached: {}", e.getMessage());
        } catch (Exception e) {
            cacheErrors.increment();
            log.warn("Failed to serialize value for cache key {}: {}", key, e.getMessage());
        }
    }
}
