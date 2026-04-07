// service/AnalyticsQueryService.java
package com.flashcore.analytics.service;

import com.flashcore.analytics.dto.GlobalStatDto;
import com.flashcore.analytics.dto.SaleStatDto;
import com.flashcore.analytics.repository.SaleEventRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

@Service
@Slf4j
public class AnalyticsQueryService {

    private final SaleEventRepository saleEventRepository;

    // Custom Micrometer metrics declared as final fields rather than
    // registered inline each call. Registering a metric multiple times
    // returns the same instance (idempotent), but repeated .counter().register()
    // calls are wasteful. Declare once at construction time.
    private final Counter productStatQueryCounter;
    private final Timer productStatQueryTimer;
    private final Counter globalStatQueryCounter;

    public AnalyticsQueryService(
            SaleEventRepository saleEventRepository,
            MeterRegistry meterRegistry) {

        this.saleEventRepository = saleEventRepository;

        // Counter: monotonically increasing. Good for "how many times was X called."
        // Tags allow slicing in Grafana: filter by type="product" vs type="global".
        this.productStatQueryCounter = Counter.builder("analytics.query.count")
                .description("Number of product-level analytics queries executed")
                .tag("type", "product")
                .register(meterRegistry);

        // Timer: records call latency distribution and count.
        // Exposes p50, p95, p99 percentiles (configured in MetricsConfig).
        // Without a Timer on this method, you have no visibility into whether
        // the MongoDB aggregation is slowing down under load.
        this.productStatQueryTimer = Timer.builder("analytics.query.latency")
                .description("Latency of product-level analytics aggregation queries")
                .tag("type", "product")
                .register(meterRegistry);

        this.globalStatQueryCounter = Counter.builder("analytics.query.count")
                .description("Number of global analytics queries executed")
                .tag("type", "global")
                .register(meterRegistry);
    }

    // windowSeconds=0 is treated as "use default window of 300 seconds (5 minutes)."
    // The 5-minute default aligns with the flash sale countdown granularity —
    // operators want to see "how many sold in the last 5 minutes of the sale."
    public Optional<SaleStatDto> getProductStats(String productId, long windowSeconds) {
        long effectiveWindow = windowSeconds <= 0 ? 300 : windowSeconds;
        Instant fromTime = Instant.now().minus(effectiveWindow, ChronoUnit.SECONDS);

        productStatQueryCounter.increment();

        return productStatQueryTimer.record(() -> {
            log.debug("Executing product aggregation: productId={}, windowSeconds={}",
                    productId, effectiveWindow);
            return saleEventRepository.aggregateProductStats(productId, fromTime);
        });
    }

    public GlobalStatDto getGlobalStats(long windowSeconds) {
        long effectiveWindow = windowSeconds <= 0 ? 300 : windowSeconds;
        Instant fromTime = Instant.now().minus(effectiveWindow, ChronoUnit.SECONDS);

        globalStatQueryCounter.increment();

        log.debug("Executing global aggregation: windowSeconds={}", effectiveWindow);
        return saleEventRepository.aggregateGlobalStats(fromTime);
    }
}