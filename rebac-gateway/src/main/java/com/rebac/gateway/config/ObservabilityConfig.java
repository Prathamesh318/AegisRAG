package com.rebac.gateway.config;

import io.micrometer.core.aop.TimedAspect;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Observability configuration for Micrometer metrics and OpenTelemetry tracing.
 *
 * <p>Enables {@code @Timed} annotation support and configures common metric tags
 * for the ReBAC Gateway service.
 */
@Configuration
public class ObservabilityConfig {

    @Bean
    public TimedAspect timedAspect(MeterRegistry registry) {
        return new TimedAspect(registry);
    }
}
