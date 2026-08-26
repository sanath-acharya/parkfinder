package com.parkpulse.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;

@Configuration
public class HttpClientConfig {

    @Bean
    public RestTemplate availabilityRestTemplate(
            ParkPulseProperties properties) {
        var avail = properties.availability();
        return buildRestTemplate(
                (int) Duration.ofSeconds(avail.connectTimeoutSeconds()).toMillis(),
                (int) Duration.ofSeconds(avail.readTimeoutSeconds()).toMillis());
    }

    @Bean
    public RestTemplate datasetRestTemplate() {
        return buildRestTemplate(10_000, 30_000);
    }

    private RestTemplate buildRestTemplate(int connectTimeoutMs, int readTimeoutMs) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeoutMs);
        factory.setReadTimeout(readTimeoutMs);
        return new RestTemplate(factory);
    }
}
