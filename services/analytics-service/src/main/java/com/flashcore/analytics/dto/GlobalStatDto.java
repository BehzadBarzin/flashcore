// dto/GlobalStatDto.java
package com.flashcore.analytics.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GlobalStatDto {
    private long totalOrders;
    private double totalRevenue;
    private Instant snapshotAt;
    private List<TopProductDto> topProducts;
}