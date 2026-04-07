// controller/MetricsController.java
package com.flashcore.analytics.controller;

import com.flashcore.analytics.dto.GlobalStatDto;
import com.flashcore.analytics.dto.SaleStatDto;
import com.flashcore.analytics.exception.AnalyticsException;
import com.flashcore.analytics.service.AnalyticsQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

// REST endpoints for historical one-shot queries.
// These are used by the analytics dashboard for:
//   - Initial page load (fetch last-hour stats before WebSocket connects)
//   - Export functionality ("download last 24h report")
//   - Monitoring scripts that poll at low frequency
//
// They are NOT used for the live streaming ticker — that goes through
// WebSocket (/topic/analytics/sales) and gRPC (StreamProductStats).
@RestController
@RequestMapping("/api/v1/analytics")
@RequiredArgsConstructor
public class MetricsController {

    private final AnalyticsQueryService analyticsQueryService;

    // GET /api/v1/analytics/products/{productId}/stats?windowSeconds=300
    @GetMapping("/products/{productId}/stats")
    public ResponseEntity<SaleStatDto> getProductStats(
            @PathVariable String productId,
            @RequestParam(defaultValue = "300") long windowSeconds) {

        return analyticsQueryService.getProductStats(productId, windowSeconds)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    // GET /api/v1/analytics/global/stats?windowSeconds=3600
    @GetMapping("/global/stats")
    public ResponseEntity<GlobalStatDto> getGlobalStats(
            @RequestParam(defaultValue = "300") long windowSeconds) {

        GlobalStatDto stats = analyticsQueryService.getGlobalStats(windowSeconds);
        return ResponseEntity.ok(stats);
    }
}