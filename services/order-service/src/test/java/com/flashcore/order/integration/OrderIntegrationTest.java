package com.flashcore.order.integration;

import com.flashcore.order.dto.CreateOrderRequest;
import com.flashcore.order.dto.OrderDto;
import com.flashcore.order.domain.Order.OrderStatus;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import com.redis.testcontainers.RedisContainer;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class OrderIntegrationTest {

    // Three PostgreSQL containers simulate the three shards.
    // Each container runs an independent PostgreSQL instance on a different port.
    @Container
    static PostgreSQLContainer<?> shard0 = new PostgreSQLContainer<>("postgres:16")
            .withDatabaseName("orders_shard0")
            .withUsername("test").withPassword("test");

    @Container
    static PostgreSQLContainer<?> shard1 = new PostgreSQLContainer<>("postgres:16")
            .withDatabaseName("orders_shard1")
            .withUsername("test").withPassword("test");

    @Container
    static PostgreSQLContainer<?> shard2 = new PostgreSQLContainer<>("postgres:16")
            .withDatabaseName("orders_shard2")
            .withUsername("test").withPassword("test");

    @Container
    static KafkaContainer kafka = new KafkaContainer(
            DockerImageName.parse("confluentinc/cp-kafka:7.6.0"));

    @Container
    static RedisContainer redis = new RedisContainer("redis:7-alpine");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("app.datasource.shard0.url", shard0::getJdbcUrl);
        registry.add("app.datasource.shard0.username", shard0::getUsername);
        registry.add("app.datasource.shard0.password", shard0::getPassword);

        registry.add("app.datasource.shard1.url", shard1::getJdbcUrl);
        registry.add("app.datasource.shard1.username", shard1::getUsername);
        registry.add("app.datasource.shard1.password", shard1::getPassword);

        registry.add("app.datasource.shard2.url", shard2::getJdbcUrl);
        registry.add("app.datasource.shard2.username", shard2::getUsername);
        registry.add("app.datasource.shard2.password", shard2::getPassword);

        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> "");
        registry.add("spring.cloud.vault.enabled", () -> "false");
        registry.add("spring.cloud.consul.enabled", () -> "false");
        registry.add("app.jwt.secret",
                () -> "test-secret-key-minimum-256-bits-long-for-hmac-sha-256-algorithm");
    }

    @LocalServerPort
    int port;

    private static final String USER_JWT    = "Bearer test.user.token";
    private static final String USER_EMAIL  = "user@test.com";
    private static final String UNIT_PRICE  = "49.99";

    // Track order IDs created across tests
    private static Long createdOrderId;
    private static final String IDEMPOTENCY_KEY_1 = "test-idempotency-key-001-unique";
    private static final String IDEMPOTENCY_KEY_2 = "test-idempotency-key-002-unique";

    @BeforeEach
    void setUp() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
    }

    @Test
    @org.junit.jupiter.api.Order(1)
    @DisplayName("Create order: returns 201 with PENDING status")
    void createOrder_returns201WithPendingStatus() {
        CreateOrderRequest request =
                new CreateOrderRequest(100L, 2, IDEMPOTENCY_KEY_1);

        OrderDto response = given()
                .contentType(ContentType.JSON)
                .header("Authorization", USER_JWT)
                .header("X-User-Email", USER_EMAIL)
                .header("X-Unit-Price", UNIT_PRICE)
                .header("Idempotency-Key", IDEMPOTENCY_KEY_1)
                .body(request)
                .when()
                .post("/api/v1/orders")
                .then()
                .statusCode(201)
                .body("status",     equalTo("PENDING"))
                .body("productId",  equalTo(100))
                .body("quantity",   equalTo(2))
                .body("totalPrice", equalTo(99.98F))
                .body("id",         notNullValue())
                .extract()
                .as(OrderDto.class);

        createdOrderId = response.id();
        assertThat(createdOrderId).isNotNull().isPositive();
    }

    @Test
    @org.junit.jupiter.api.Order(2)
    @DisplayName("Idempotency: duplicate request with same key returns original order (not a new one)")
    void createOrder_duplicateRequest_returnsOriginalOrder() {
        CreateOrderRequest request =
                new CreateOrderRequest(100L, 2, IDEMPOTENCY_KEY_1);

        // Send the exact same request a second time
        OrderDto duplicate = given()
                .contentType(ContentType.JSON)
                .header("Authorization", USER_JWT)
                .header("X-User-Email", USER_EMAIL)
                .header("X-Unit-Price", UNIT_PRICE)
                .header("Idempotency-Key", IDEMPOTENCY_KEY_1)
                .body(request)
                .when()
                .post("/api/v1/orders")
                .then()
                // 200 for a duplicate (cached), not 201 (new creation)
                .statusCode(200)
                .extract()
                .as(OrderDto.class);

        // The returned order ID must be THE SAME as the original — not a new order
        assertThat(duplicate.id())
                .as("Duplicate request must return the original order ID, not create a new one")
                .isEqualTo(createdOrderId);
    }

    @Test
    @org.junit.jupiter.api.Order(3)
    @DisplayName("Get order: authenticated user can retrieve their own order")
    void getOrder_authenticatedUser_returnsOrder() {
        given()
                .header("Authorization", USER_JWT)
                .when()
                .get("/api/v1/orders/" + createdOrderId)
                .then()
                .statusCode(200)
                .body("id",     equalTo(createdOrderId.intValue()))
                .body("status", equalTo("PENDING"));
    }

    @Test
    @org.junit.jupiter.api.Order(4)
    @DisplayName("Order history: returns paginated list of user's orders")
    void getOrderHistory_returnsPaginatedOrders() {
        // Create a second order first
        given()
                .contentType(ContentType.JSON)
                .header("Authorization", USER_JWT)
                .header("X-User-Email", USER_EMAIL)
                .header("X-Unit-Price", UNIT_PRICE)
                .header("Idempotency-Key", IDEMPOTENCY_KEY_2)
                .body(new CreateOrderRequest(200L, 1, IDEMPOTENCY_KEY_2))
                .when()
                .post("/api/v1/orders")
                .then()
                .statusCode(201);

        // Retrieve order history
        given()
                .header("Authorization", USER_JWT)
                .queryParam("page", 0)
                .queryParam("size", 20)
                .when()
                .get("/api/v1/orders")
                .then()
                .statusCode(200)
                .body("totalElements", org.hamcrest.Matchers.greaterThanOrEqualTo(2));
    }

    @Test
    @org.junit.jupiter.api.Order(5)
    @DisplayName("Cancel order: PENDING order transitions to CANCELLED")
    void cancelOrder_pendingOrder_returnsCancelled() {
        given()
                .header("Authorization", USER_JWT)
                .when()
                .post("/api/v1/orders/" + createdOrderId + "/cancel")
                .then()
                .statusCode(200)
                .body("status", equalTo("CANCELLED"));
    }

    @Test
    @org.junit.jupiter.api.Order(6)
    @DisplayName("Cancel order: already CANCELLED order — returns 409")
    void cancelOrder_alreadyCancelled_returns409() {
        // The order was cancelled in the previous test
        given()
                .header("Authorization", USER_JWT)
                .when()
                .post("/api/v1/orders/" + createdOrderId + "/cancel")
                .then()
                .statusCode(409)
                .body("title", equalTo("Invalid Order State Transition"));
    }

    @Test
    @org.junit.jupiter.api.Order(7)
    @DisplayName("Sharding: users on different shards each see only their own orders")
    void sharding_usersSeeOnlyOwnOrders() {
        // User 1 (shard 1) creates an order
        // User 2 (shard 2) creates an order
        // Each user queries their history and sees only their own orders.
        // This verifies the ShardKeyAspect correctly isolates data by userId.

        // In a real test, USER_JWT would differ per user.
        // Here we verify shard routing does not mix up users within the same test run.
        // The database-level check: each shard container only has orders for its users.

        // Since Testcontainers spins up three independent databases, we verify
        // that orders created by our test user (assumed userId=1, shard=1)
        // exist on shard1's container and NOT on shard0 or shard2.
        // This low-level verification requires direct JDBC access:
        try (var conn = java.sql.DriverManager.getConnection(
                shard1.getJdbcUrl(), shard1.getUsername(), shard1.getPassword());
             var stmt = conn.createStatement();
             var rs = stmt.executeQuery(
                     "SELECT COUNT(*) FROM orders WHERE user_id = 1")) {
            rs.next();
            int countOnCorrectShard = rs.getInt(1);
            assertThat(countOnCorrectShard)
                    .as("userId=1 orders must exist on shard 1 (1 % 3 = 1)")
                    .isGreaterThan(0);
        } catch (Exception e) {
            throw new RuntimeException("Shard verification JDBC query failed", e);
        }

        try (var conn = java.sql.DriverManager.getConnection(
                shard0.getJdbcUrl(), shard0.getUsername(), shard0.getPassword());
             var stmt = conn.createStatement();
             var rs = stmt.executeQuery(
                     "SELECT COUNT(*) FROM orders WHERE user_id = 1")) {
            rs.next();
            int countOnWrongShard = rs.getInt(1);
            assertThat(countOnWrongShard)
                    .as("userId=1 orders must NOT exist on shard 0")
                    .isZero();
        } catch (Exception e) {
            throw new RuntimeException("Shard isolation JDBC query failed", e);
        }
    }

    @Test
    @org.junit.jupiter.api.Order(8)
    @DisplayName("Kafka: order.created event published after successful order creation")
    void kafka_orderCreatedEventPublished() throws Exception {
        // Consume from the order.created topic and verify an event was published
        Properties consumerProps = new Properties();
        consumerProps.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,
                kafka.getBootstrapServers());
        consumerProps.put(ConsumerConfig.GROUP_ID_CONFIG,
                "integration-test-consumer");
        consumerProps.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG,
                StringDeserializer.class);
        consumerProps.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG,
                StringDeserializer.class);
        // read_committed: only see messages from committed Kafka transactions.
        // Without this, messages from aborted transactions would also be visible.
        consumerProps.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");
        consumerProps.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");

        List<ConsumerRecord<String, String>> records = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer =
                     new KafkaConsumer<>(consumerProps)) {
            consumer.subscribe(List.of("order.created"));

            // Poll for up to 10 seconds to allow the producer's transaction to commit
            long deadline = System.currentTimeMillis() + 10_000;
            while (System.currentTimeMillis() < deadline && records.isEmpty()) {
                var polled = consumer.poll(Duration.ofMillis(500));
                polled.forEach(records::add);
            }
        }

        assertThat(records)
                .as("At least one order.created event must have been published to Kafka")
                .isNotEmpty();

        // The message key is the userId — all events for a user are on the same partition
        ConsumerRecord<String, String> event = records.get(0);
        assertThat(event.key())
                .as("Kafka message key must be the userId (for partition affinity)")
                .matches("\\\\d+");
        assertThat(event.value())
                .contains("orderId")
                .contains("userId")
                .contains("productId");
    }
}