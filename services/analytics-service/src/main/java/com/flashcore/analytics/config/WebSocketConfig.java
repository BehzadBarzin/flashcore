// config/WebSocketConfig.java
package com.flashcore.analytics.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

@Configuration
@EnableWebSocketMessageBroker
// @EnableWebSocketMessageBroker switches Spring MVC into WebSocket mode,
// replacing the simple WebSocket handler with a full STOMP message broker.
// This is what enables the /topic/* publish/subscribe model.
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        // enableSimpleBroker creates an in-memory STOMP broker for /topic/* destinations.
        // In-memory means: if this service restarts, all WebSocket subscriptions are lost
        // and clients must reconnect. For high availability, replace with an external
        // broker (RabbitMQ + STOMP plugin) so multiple instances share subscription state.
        registry.enableSimpleBroker("/topic");

        // setApplicationDestinationPrefixes: messages sent from clients to /app/*
        // are routed to @MessageMapping methods in controllers.
        // Analytics is primarily push (server → client), but /app could handle
        // client subscription preferences in a future version.
        registry.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        // /ws is the HTTP URL clients upgrade to WebSocket on.
        // withSockJS() provides a fallback transport for environments that
        // block WebSocket (corporate proxies, some mobile networks).
        // SockJS negotiates the best available transport: WebSocket → XHR-streaming → long-polling.
        registry.addEndpoint("/ws")
                .setAllowedOriginPatterns("*")
                .withSockJS();
    }
}