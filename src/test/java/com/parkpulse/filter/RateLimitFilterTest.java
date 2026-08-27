package com.parkpulse.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.parkpulse.config.ParkPulseProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimitFilterTest {

    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    void disabled_allowsAllRequestsThrough() throws Exception {
        RateLimitFilter filter = buildFilter(new ParkPulseProperties.RateLimitProperties(false, 1, 1, 60));

        for (int i = 0; i < 5; i++) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/carparks/nearby");
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(request, response, new MockFilterChain());
            assertThat(response.getStatus()).isEqualTo(200);
        }
    }

    @Test
    void enabled_allowsRequestsWithinCapacityThenRejects() throws Exception {
        RateLimitFilter filter = buildFilter(new ParkPulseProperties.RateLimitProperties(true, 2, 1, 60));
        String clientIp = "10.0.0.1";

        MockHttpServletResponse first = performFrom(filter, clientIp);
        MockHttpServletResponse second = performFrom(filter, clientIp);
        MockHttpServletResponse third = performFrom(filter, clientIp);

        assertThat(first.getStatus()).isEqualTo(200);
        assertThat(second.getStatus()).isEqualTo(200);
        assertThat(third.getStatus()).isEqualTo(429);
        assertThat(third.getHeader("Retry-After")).isNotNull();
        assertThat(third.getContentAsString()).contains("RATE_LIMIT_EXCEEDED");
    }

    @Test
    void enabled_tracksBucketsIndependentlyPerClient() throws Exception {
        RateLimitFilter filter = buildFilter(new ParkPulseProperties.RateLimitProperties(true, 1, 1, 60));

        MockHttpServletResponse clientA = performFrom(filter, "10.0.0.1");
        MockHttpServletResponse clientB = performFrom(filter, "10.0.0.2");

        assertThat(clientA.getStatus()).isEqualTo(200);
        assertThat(clientB.getStatus()).isEqualTo(200);
    }

    @Test
    void enabled_usesFirstHopOfXForwardedForAsClientKey() throws Exception {
        RateLimitFilter filter = buildFilter(new ParkPulseProperties.RateLimitProperties(true, 1, 1, 60));

        MockHttpServletRequest request1 = new MockHttpServletRequest("GET", "/api/v1/carparks/nearby");
        request1.addHeader("X-Forwarded-For", "203.0.113.5, 10.0.0.1");
        MockHttpServletResponse response1 = new MockHttpServletResponse();
        filter.doFilter(request1, response1, new MockFilterChain());

        MockHttpServletRequest request2 = new MockHttpServletRequest("GET", "/api/v1/carparks/nearby");
        request2.addHeader("X-Forwarded-For", "203.0.113.5, 10.0.0.2");
        MockHttpServletResponse response2 = new MockHttpServletResponse();
        filter.doFilter(request2, response2, new MockFilterChain());

        assertThat(response1.getStatus()).isEqualTo(200);
        // Same original client (203.0.113.5) despite a different proxy hop -> shares the bucket.
        assertThat(response2.getStatus()).isEqualTo(429);
    }

    private MockHttpServletResponse performFrom(RateLimitFilter filter, String remoteAddr) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/carparks/nearby");
        request.setRemoteAddr(remoteAddr);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    private RateLimitFilter buildFilter(ParkPulseProperties.RateLimitProperties rateLimitProperties) {
        ParkPulseProperties properties = new ParkPulseProperties(
                new ParkPulseProperties.DatasetProperties("", "", 500),
                new ParkPulseProperties.AvailabilityProperties("", 5, 15),
                new ParkPulseProperties.FreshnessProperties(10),
                new ParkPulseProperties.SyncProperties("0 */5 * * * *"),
                new ParkPulseProperties.SearchProperties(10000, 50, 2000, 10),
                new ParkPulseProperties.CacheProperties(true, 60, 500),
                rateLimitProperties
        );
        return new RateLimitFilter(properties, objectMapper, new SimpleMeterRegistry());
    }
}
