// test/kafka/SaleEventConsumerTest.java
package com.flashcore.analytics.kafka;

import com.flashcore.analytics.domain.SaleEventDocument;
import com.flashcore.analytics.dto.OrderCreatedEvent;
import com.flashcore.analytics.dto.SaleEventMessage;
import com.flashcore.analytics.repository.SaleEventRepository;
import com.flashcore.analytics.service.AnalyticsBroadcastService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.Acknowledgment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SaleEventConsumerTest {

    @Mock private SaleEventRepository saleEventRepository;
    @Mock private AnalyticsBroadcastService broadcastService;
    @Mock private Acknowledgment acknowledgment;

    private SaleEventConsumer consumer;

    @BeforeEach
    void setUp() {
        // SimpleMeterRegistry is an in-memory registry suitable for unit tests.
        // It does not export metrics anywhere but correctly tracks counter/timer state.
        consumer = new SaleEventConsumer(
                saleEventRepository,
                broadcastService,
                new SimpleMeterRegistry()
        );
    }

    private ConsumerRecord<String, OrderCreatedEvent> buildRecord(OrderCreatedEvent event) {
        return new ConsumerRecord<>("order.created", 0, 100L, event.getOrderId(), event);
    }

    @Test
    void consume_whenNewEvent_shouldPersistToMongoAndBroadcastAndAcknowledge() {
        OrderCreatedEvent event = OrderCreatedEvent.builder()
                .orderId("order-001")
                .userId("user-123")
                .productId("P42")
                .productName("Flash Widget")
                .quantity(2)
                .totalPrice(new BigDecimal("39.98"))
                .status("COMPLETED")
                .createdAt(Instant.now())
                .build();

        when(saleEventRepository.findByOrderId("order-001")).thenReturn(Optional.empty());

        consumer.consume(buildRecord(event), acknowledgment);

        // Capture what was saved to MongoDB and assert field correctness.
        ArgumentCaptor<SaleEventDocument> docCaptor =
                ArgumentCaptor.forClass(SaleEventDocument.class);
        verify(saleEventRepository).save(docCaptor.capture());

        SaleEventDocument saved = docCaptor.getValue();
        assertThat(saved.getOrderId()).isEqualTo("order-001");
        assertThat(saved.getProductId()).isEqualTo("P42");
        assertThat(saved.getQuantity()).isEqualTo(2);
        // 39.98 * 100 = 3998 cents. Assert exact value to catch floating-point bugs.
        assertThat(saved.getTotalPriceCents()).isEqualTo(3998L);
        assertThat(saved.getStatus()).isEqualTo("COMPLETED");

        // Broadcast must fire for every new event.
        ArgumentCaptor<SaleEventMessage> msgCaptor =
                ArgumentCaptor.forClass(SaleEventMessage.class);
        verify(broadcastService).broadcastSaleEvent(msgCaptor.capture());
        assertThat(msgCaptor.getValue().getProductId()).isEqualTo("P42");
        assertThat(msgCaptor.getValue().getEventType()).isEqualTo("SALE_COMPLETED");

        // Manual ack must be called exactly once, AFTER both persist and broadcast.
        verify(acknowledgment, times(1)).acknowledge();
    }

    @Test
    void consume_whenDuplicateOrderId_shouldSkipPersistAndStillAcknowledge() {
        // A duplicate arrives when the consumer restarts after a crash mid-acknowledgment.
        // The event was already saved on the first delivery; the second delivery
        // must be silently dropped and acknowledged so Kafka offset advances.
        OrderCreatedEvent event = OrderCreatedEvent.builder()
                .orderId("order-dup-001")
                .userId("user-456")
                .productId("P99")
                .productName("Widget")
                .quantity(1)
                .totalPrice(new BigDecimal("19.99"))
                .status("COMPLETED")
                .createdAt(Instant.now())
                .build();

        // Simulate: findByOrderId returns an existing document (already processed).
        when(saleEventRepository.findByOrderId("order-dup-001"))
                .thenReturn(Optional.of(new SaleEventDocument()));

        consumer.consume(buildRecord(event), acknowledgment);

        // save() must NOT be called — we deduplicated before writing.
        verify(saleEventRepository, never()).save(any());
        // broadcastService must NOT be called — no new event to broadcast.
        verify(broadcastService, never()).broadcastSaleEvent(any());
        // Acknowledgment MUST still be called — if we don't ack, Kafka redelivers
        // this duplicate endlessly, creating a permanent poison-pill scenario.
        verify(acknowledgment, times(1)).acknowledge();
    }

    @Test
    void consume_whenPriceHasInvalidPrecision_shouldThrowWithoutAcknowledging() {
        // A price of 19.999 cannot be converted to exact cents (longValueExact throws).
        // This represents a bug in order-service — we must not silently corrupt data.
        // @RetryableTopic will route this to the DLT after max attempts.
        OrderCreatedEvent event = OrderCreatedEvent.builder()
                .orderId("order-bad-price")
                .userId("user-789")
                .productId("P11")
                .productName("Broken Widget")
                .quantity(1)
                .totalPrice(new BigDecimal("19.999"))  // 3 decimal places — invalid
                .status("COMPLETED")
                .createdAt(Instant.now())
                .build();

        when(saleEventRepository.findByOrderId("order-bad-price"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> consumer.consume(buildRecord(event), acknowledgment))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("order-bad-price");

        // Must not acknowledge — re-throwing signals Spring Kafka to route to retry/DLT.
        // If we acknowledged here, the bad message would be silently discarded,
        // hiding the upstream data quality bug forever.
        verify(acknowledgment, never()).acknowledge();
        verify(saleEventRepository, never()).save(any());
    }

    @Test
    void consume_whenMongoSaveFails_shouldThrowWithoutAcknowledging() {
        // MongoDB is temporarily unavailable (network hiccup, container restart).
        // Re-throwing causes @RetryableTopic to retry with exponential backoff.
        // After 4 attempts, the message goes to the DLT — it is never lost.
        OrderCreatedEvent event = OrderCreatedEvent.builder()
                .orderId("order-mongo-fail")
                .userId("user-111")
                .productId("P55")
                .productName("Widget")
                .quantity(1)
                .totalPrice(new BigDecimal("9.99"))
                .status("COMPLETED")
                .createdAt(Instant.now())
                .build();

        when(saleEventRepository.findByOrderId("order-mongo-fail"))
                .thenReturn(Optional.empty());
        when(saleEventRepository.save(any()))
                .thenThrow(new RuntimeException("MongoDB connection refused"));

        assertThatThrownBy(() -> consumer.consume(buildRecord(event), acknowledgment))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("MongoDB connection refused");

        verify(acknowledgment, never()).acknowledge();
        // broadcastService must not be called — we failed before persisting.
        // Broadcasting a sale that was never durably saved would show phantom
        // revenue on the dashboard that disappears after the next page refresh.
        verify(broadcastService, never()).broadcastSaleEvent(any());
    }
}