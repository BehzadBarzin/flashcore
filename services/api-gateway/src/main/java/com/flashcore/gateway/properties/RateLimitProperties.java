// src/main/java/com/flashcore/gateway/properties/RateLimitProperties.java
package com.flashcore.gateway.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "flashcore.rate-limit")
public class RateLimitProperties {
    private int defaultReplenishRate = 10;
    private int defaultBurstCapacity = 20;
    private int flashSaleReplenishRate = 50;
    private int flashSaleBurstCapacity = 100;
}