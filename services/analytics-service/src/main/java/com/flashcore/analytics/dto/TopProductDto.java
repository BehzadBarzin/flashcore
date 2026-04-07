// dto/TopProductDto.java
package com.flashcore.analytics.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TopProductDto {
    private String productId;
    private String productName;
    private long unitsSold;
    private double revenue;
}