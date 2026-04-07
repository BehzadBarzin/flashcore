package com.flashcore.notification.integration;

import com.flashcore.notification.dto.OrderCreatedEvent;
import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.store.FolderException;
import com.icegreen.greenmail.util.ServerSetupTest;
import jakarta.mail.internet.MimeMessage;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.serializer.JsonSerializer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import com.redis.testcontainers.RedisContainer;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class NotificationIntegrationTest {

    @Container
    static KafkaContainer kafka = new KafkaContainer(
            DockerImageName.parse("confluentinc/cp-kafka:7.6.0"));

    @Container
    static RedisContainer redis = new RedisContainer("redis:7-alpine");

    // GreenMailExtension starts an in-process SMTP server on port 3025
    // (ServerSetupTest.SMTP). JavaMailSender is configured to point to it
    // via DynamicPropertySource below.
    @RegisterExtension
    static GreenMailExtension greenMail = new GreenMailExtension(ServerSetupTest.SMTP)
            .withConfiguration(GreenMailConfiguration.aConfig()
                    .withUser("noreply@flashcore.com", "test-password"))
            .withPerMethodLifecycle(false);  // keep server running across all test methods

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> "");
        // Point JavaMailSender to GreenMail's in-process SMTP server
        registry.add("spring.mail.host", () -> "localhost");
        registry.add("spring.mail.port", () -> ServerSetupTest.SMTP.getPort());
        registry.add("spring.mail.username", () -> "noreply@flashcore.com");
        registry.add("spring.mail.password", () -> "test-password");
        registry.add("spring.mail.properties.mail.smtp.auth", () -> "true");
        registry.add("spring.mail.properties.mail.smtp.starttls.enable", () -> "false");
        registry.add("spring.cloud.vault.enabled", () -> "false");
        registry.add("spring.cloud.consul.enabled", () -> "false");
        registry.add("app.jwt.secret",
                () -> "test-secret-key-minimum-256-bits-long-for-hmac-sha-256-algorithm");
    }

    private KafkaTemplate<String, Object> testProducer;

    @BeforeEach
    void setUp() throws FolderException {
        Map<String, Object> props = Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JsonSerializer.class
        );
        testProducer = new KafkaTemplate<>(
                new DefaultKafkaProducerFactory<>(props));
        greenMail.purgeEmailFromAllMailboxes();
    }

    @Test
    @DisplayName("order.created event → email delivered to correct recipient")
    void orderCreatedEvent_triggersEmailDelivery() throws Exception {
        Long orderId = 1001L;
        String recipientEmail = "customer@test.com";

        OrderCreatedEvent event = new OrderCreatedEvent(
                orderId, 42L, 100L, 2,
                BigDecimal.valueOf(99.98),
                recipientEmail,
                Instant.now()
        );

        // Produce to the order.created topic as a test producer
        testProducer.send(new ProducerRecord<>("order.created",
                String.valueOf(event.userId()), event));

        // Wait up to 15 seconds for the consumer to process and send the email.
        // GreenMail.waitForIncomingEmail() blocks until the expected count arrives
        // or the timeout expires.
        boolean emailReceived = greenMail.waitForIncomingEmail(15_000L, 1);
        assertThat(emailReceived)
                .as("Expected 1 email to be received by GreenMail within 15 seconds")
                .isTrue();

        MimeMessage[] receivedMessages = greenMail.getReceivedMessages();
        assertThat(receivedMessages).hasSize(1);

        MimeMessage received = receivedMessages[0];
        assertThat(received.getAllRecipients())
                .anyMatch(addr -> addr.toString().equals(recipientEmail));
        assertThat(received.getSubject())
                .contains(String.valueOf(orderId));

        // Verify the email body contains the order details
        String body = (String) received.getContent();
        assertThat(body).contains(String.valueOf(orderId));
    }

    @Test
    @DisplayName("Duplicate order.created event → only one email sent (deduplication)")
    void duplicateOrderCreatedEvent_onlyOneEmailSent() throws Exception {
        Long orderId = 1002L;
        String recipientEmail = "customer2@test.com";

        OrderCreatedEvent event = new OrderCreatedEvent(
                orderId, 43L, 101L, 1,
                BigDecimal.valueOf(49.99),
                recipientEmail,
                Instant.now()
        );

        // Produce the same event twice (simulating a Kafka replay)
        testProducer.send(new ProducerRecord<>("order.created",
                String.valueOf(event.userId()), event));
        testProducer.send(new ProducerRecord<>("order.created",
                String.valueOf(event.userId()), event));

        // Wait for the first email
        boolean firstEmailReceived = greenMail.waitForIncomingEmail(15_000L, 1);
        assertThat(firstEmailReceived).isTrue();

        // Wait an additional 5 seconds to ensure a second email does NOT arrive
        TimeUnit.SECONDS.sleep(5);

        MimeMessage[] receivedMessages = greenMail.getReceivedMessages();
        assertThat(receivedMessages)
                .as("Exactly 1 email must be sent despite 2 duplicate Kafka events")
                .hasSize(1);
    }

    @Test
    @DisplayName("Malformed event → sent to DLT, main consumer continues")
    void malformedEvent_sentToDlt_consumerContinues() throws Exception {
        // A valid event with a different orderId, processed AFTER the malformed one
        Long validOrderId = 1003L;

        // Produce a malformed JSON payload directly (bypassing type serialization)
        org.apache.kafka.clients.producer.KafkaProducer<String, String> rawProducer =
                new org.apache.kafka.clients.producer.KafkaProducer<>(Map.of(
                        ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                        ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                        ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class
                ));
        rawProducer.send(new ProducerRecord<>("order.created", "key",
                "{this is not valid json at all!}"));
        rawProducer.close();

        // Produce a valid event after the malformed one
        OrderCreatedEvent validEvent = new OrderCreatedEvent(
                validOrderId, 44L, 102L, 1,
                BigDecimal.valueOf(29.99),
                "valid@test.com",
                Instant.now()
        );
        testProducer.send(new ProducerRecord<>("order.created",
                String.valueOf(validEvent.userId()), validEvent));

        // The valid event must be processed even though the malformed one preceded it.
        // This verifies that the DLT mechanism prevents the consumer from being stuck.
        boolean emailReceived = greenMail.waitForIncomingEmail(20_000L, 1);
        assertThat(emailReceived)
                .as("Valid event after malformed message must still be processed")
                .isTrue();

        assertThat(greenMail.getReceivedMessages())
                .anyMatch(msg -> {
                    try {
                        return msg.getAllRecipients()[0].toString().equals("valid@test.com");
                    } catch (Exception e) {
                        return false;
                    }
                });
    }
}