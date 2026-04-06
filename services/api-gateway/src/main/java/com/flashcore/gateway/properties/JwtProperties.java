// src/main/java/com/flashcore/gateway/properties/JwtProperties.java
package com.flashcore.gateway.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "flashcore.jwt")
public class JwtProperties {
    private String secret;
}