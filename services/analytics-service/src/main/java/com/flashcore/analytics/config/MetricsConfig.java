// config/MetricsConfig.java
package com.flashcore.analytics.config;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.actuate.autoconfigure.metrics.MeterRegistryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

@Configuration
public class MetricsConfig {

    // Global tags applied to every metric from this service.
    // In Grafana dashboards, you can filter by service="analytics-service"
    // to isolate metrics from this service in a shared Prometheus instance.
    @Bean
    public MeterRegistryCustomizer<MeterRegistry> analyticsMetricsCustomizer() {
        return registry -> registry.config()
                .commonTags("service", "analytics-service", "env", "production");
    }

    // Dedicated thread pool for WebSocket broadcasts.
    // Why isolate this pool?
    //   SimpMessagingTemplate.convertAndSend() may block if the WebSocket send
    //   buffer is full (slow client). If broadcasts run on the Kafka consumer thread,
    //   a single slow WebSocket client blocks that Kafka partition indefinitely.
    //   With a dedicated pool (corePoolSize=4, max=16), slow clients block broadcast
    //   threads — the Kafka consumer thread is unaffected and continues processing.
    //
    //   The queue capacity of 500 provides a 500-message buffer for burst scenarios
    //   (flash sale start). If the queue fills up, new broadcasts are rejected
    //   (CallerRunsPolicy would block the Kafka thread — avoid it here).
    @Bean(name = "broadcastExecutor")
    public Executor broadcastExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(16);
        executor.setQueueCapacity(500);
        executor.setThreadNamePrefix("broadcast-");
        executor.setRejectedExecutionHandler((r, e) -> {
            // Log dropped broadcasts rather than crashing. A dropped broadcast
            // means one WebSocket push was missed; the client gets the next
            // scheduled stats push in 5 seconds.
            // Using SLF4J here is safe because the handler runs on the rejecting thread.
            System.err.println("Broadcast task rejected — queue full, dropping message");
        });
        executor.initialize();
        return executor;
    }
}