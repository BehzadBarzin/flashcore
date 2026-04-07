// service/AnalyticsBroadcastService.java
package com.flashcore.analytics.service;

import com.flashcore.analytics.dto.GlobalStatDto;
import com.flashcore.analytics.dto.SaleEventMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

// ─────────────────────────────────────────────────────────────────
// STOMP Topic Design:
//
//  /topic/analytics/sales   — raw sale event pushed on every order
//  /topic/analytics/stats   — aggregated global stats pushed every 5 seconds
//
// Why two separate topics?
//   /sales is high-frequency and lightweight (one message per order).
//   The frontend ticker component subscribes to /sales to show a
//   scrolling feed of "User bought Product X for $Y."
//
//   /stats is low-frequency and heavyweight (contains aggregated totals).
//   The KPI cards and charts subscribe to /stats for summary numbers.
//
//   Merging them into one topic would force the charts to re-compute
//   on every single sale event (potentially 100/second), instead of
//   consuming pre-aggregated data every 5 seconds. This would peg the
//   browser CPU during peak load.
// ─────────────────────────────────────────────────────────────────
@Service
@RequiredArgsConstructor
@Slf4j
public class AnalyticsBroadcastService {

    private final SimpMessagingTemplate messagingTemplate;
    private final AnalyticsQueryService analyticsQueryService;

    // @Async("broadcastExecutor") runs this method on the dedicated broadcast
    // thread pool defined in MetricsConfig. This decouples the Kafka consumer
    // thread from the WebSocket push latency. If 100 WebSocket clients are slow
    // to receive, the broadcast thread pool absorbs the delay; the Kafka consumer
    // thread acknowledges the message immediately and moves to the next record.
    @Async("broadcastExecutor")
    public void broadcastSaleEvent(SaleEventMessage message) {
        try {
            messagingTemplate.convertAndSend("/topic/analytics/sales", message);
            log.debug("Broadcasted sale event to /topic/analytics/sales: productId={}",
                    message.getProductId());
        } catch (Exception e) {
            // WebSocket push failure is non-fatal. The event is already persisted in MongoDB.
            // Subscribers will receive the next aggregated stats push in ≤5 seconds.
            log.warn("Failed to broadcast sale event to WebSocket: {}", e.getMessage());
        }
    }

    // @Scheduled(fixedRate=5000): runs every 5 seconds, regardless of how long
    // the previous execution took. If execution takes 6 seconds (slow MongoDB),
    // the next run starts immediately after the previous finishes (no queuing).
    //
    // For production: use fixedDelay instead of fixedRate if the aggregation
    // query is slow — fixedDelay waits 5 seconds AFTER the previous execution
    // completes, preventing concurrent executions of the same scheduled method.
    @Scheduled(fixedRate = 5000)
    public void broadcastGlobalStats() {
        try {
            // Default 5-minute window for the scheduled push.
            GlobalStatDto stats = analyticsQueryService.getGlobalStats(300);
            messagingTemplate.convertAndSend("/topic/analytics/stats", stats);
            log.debug("Broadcasted global stats: totalOrders={}, totalRevenue={}",
                    stats.getTotalOrders(), stats.getTotalRevenue());
        } catch (Exception e) {
            // A failed stats push skips one cycle. The next push in 5 seconds
            // will include the missed data (MongoDB has it). Transient failures
            // in a dashboard push are acceptable; they should never propagate
            // to the Kafka consumer pipeline.
            log.warn("Failed to broadcast global stats: {}", e.getMessage());
        }
    }
}