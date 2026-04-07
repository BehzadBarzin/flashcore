package com.flashcore.inventory.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

// @EnableWebSocketMessageBroker enables Spring's STOMP-over-WebSocket
// infrastructure. This sets up:
//   1. A WebSocket handshake endpoint (registered in registerStompEndpoints)
//   2. An in-memory message broker (configured in configureMessageBroker)
//   3. SimpMessagingTemplate — autowired anywhere to push server-initiated messages
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        // Enable the in-process message broker for /topic and /queue destinations.
        // /topic destinations use publish-subscribe semantics: one message is
        // delivered to ALL active subscribers.
        // /queue destinations use point-to-point semantics: delivered to ONE subscriber.
        //
        // PRODUCTION NOTE: This is an in-memory broker — it exists within one JVM.
        // In a multi-instance deployment, a WebSocket connection to instance A
        // cannot receive a message sent via instance B's SimpMessagingTemplate.
        // For multi-instance deployments, replace with a full STOMP broker relay
        // pointing to RabbitMQ (which supports STOMP natively):
        //   registry.enableStompBrokerRelay("/topic", "/queue")
        //     .setRelayHost("rabbitmq")
        //     .setRelayPort(61613);
        // All instances then relay through RabbitMQ, which fans out to all subscribers.
        registry.enableSimpleBroker("/topic", "/queue");

        // Application destination prefix: STOMP SEND frames to /app/...
        // are routed to @MessageMapping methods in @Controller classes.
        // Without this prefix, client-sent messages and broker topics would
        // be in the same namespace and could collide.
        registry.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        // The HTTP URL where browsers initiate the WebSocket upgrade.
        // Clients connect to ws://inventory-service/ws (or wss:// in production).
        registry.addEndpoint("/ws")
                // Allow the storefront and analytics origins to connect.
                // "*" would be too permissive — restrict to actual client origins.
                .setAllowedOrigins(
                        "<http://localhost:3000>",      // flashcore-store (dev)
                        "<http://localhost:3001>",      // flashcore-analytics (dev)
                        "<https://flashcore.com>",      // production store
                        "<https://analytics.flashcore.com>"  // production analytics
                )
                // SockJS enables fallback transports for environments that
                // block WebSocket. The browser's SockJS client negotiates the
                // best available transport automatically.
                .withSockJS();
    }
}