package com.rebac.gateway.config;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Per-user token-bucket rate limiter backed by Bucket4j for query and ingestion endpoints.
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE - 10)
@RequiredArgsConstructor
@Slf4j
public class RateLimitFilter extends OncePerRequestFilter {

    private final MeterRegistry meterRegistry;

    @Value("${app.rate-limit.query-per-minute:60}")
    private int queryPerMinute;

    @Value("${app.rate-limit.ingest-per-minute:30}")
    private int ingestPerMinute;

    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
    private Counter rejectedCounter;

    @PostConstruct
    void init() {
        this.rejectedCounter = Counter.builder("rebac.ratelimit.rejected")
                .description("Number of API requests rejected by Bucket4j rate limiter")
                .register(meterRegistry);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        String path = request.getRequestURI();
        String tier;
        int limit;
        if ("/api/v1/query".equals(path) || "/api/v1/query/stream".equals(path)) {
            tier = "query";
            limit = Math.max(1, queryPerMinute);
        } else if ("/api/v1/admin/ingest".equals(path) || "/api/v1/admin/documents/upload".equals(path)) {
            tier = "ingest";
            limit = Math.max(1, ingestPerMinute);
        } else {
            filterChain.doFilter(request, response);
            return;
        }

        String actor = resolveActorKey(request);
        String bucketKey = tier + ":" + actor;
        Bucket bucket = buckets.computeIfAbsent(bucketKey, k -> createBucket(limit));
        ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);

        if (probe.isConsumed()) {
            response.setHeader("X-RateLimit-Remaining", String.valueOf(probe.getRemainingTokens()));
            response.setHeader("X-RateLimit-Limit", String.valueOf(limit));
            filterChain.doFilter(request, response);
            return;
        }

        long waitSeconds = Math.max(1L, TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()));
        rejectedCounter.increment();
        log.warn("Rate limit exceeded for key={} (tier={}, limit={}/min)", bucketKey, tier, limit);

        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("Retry-After", String.valueOf(waitSeconds));
        response.setHeader("X-RateLimit-Remaining", "0");
        response.getWriter().write(
                "{\"error\":\"rate_limit_exceeded\",\"message\":\"Too many " + tier
                        + " requests. Retry in " + waitSeconds + "s.\",\"retryAfterSeconds\":" + waitSeconds + "}"
        );
    }

    private Bucket createBucket(int capacityPerMinute) {
        Bandwidth limit = Bandwidth.builder()
                .capacity(capacityPerMinute)
                .refillGreedy(capacityPerMinute, Duration.ofMinutes(1))
                .build();
        return Bucket.builder().addLimit(limit).build();
    }

    private String resolveActorKey(HttpServletRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getName() != null && !"anonymousUser".equals(auth.getName())) {
            return auth.getName();
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
