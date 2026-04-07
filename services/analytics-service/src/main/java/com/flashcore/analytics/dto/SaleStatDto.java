// dto/SaleStatDto.java
package com.flashcore.analytics.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SaleStatDto {
    private String productId;
    private String productName;
    private long unitsSold;
    private double revenue;       // already divided by 100 from cents
    private long orderCount;
    private Instant snapshotAt;
}