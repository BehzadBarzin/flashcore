package com.flashcore.inventory.integration;

import com.flashcore.inventory.dto.InventoryDto;
import com.flashcore.inventory.dto.ReserveStockRequest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import com.redis.testcontainers.RedisContainer;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class InventoryIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16")
            .withDatabaseName("inventory_it_db")
            .withUsername("test")
            .withPassword("test");

    @Container
    static RedisContainer redis = new RedisContainer("redis:7-alpine");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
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

    // The product ID we use across all tests in this class.
    // Static so it persists between @Test methods.
    private static final Long TEST_PRODUCT_ID = 1001L;
    private static final int  INITIAL_STOCK   = 10;

    private static final String ADMIN_JWT    = "Bearer test.admin.token";
    private static final String SERVICE_JWT  = "Bearer test.service.token";

    @BeforeEach
    void setUp() {
        RestAssured.port = port;
        RestAssured.baseURI = "<http://localhost>";
    }

    @Test
    @Order(1)
    @DisplayName("Setup: create inventory with 10 units for the flash sale test")
    void setup_createInventory() {
        given()
                .contentType(ContentType.JSON)
                .header("Authorization", ADMIN_JWT)
                .queryParam("productId", TEST_PRODUCT_ID)
                .queryParam("initialStock", INITIAL_STOCK)
                .when()
                .post("/api/v1/inventory")
                .then()
                .statusCode(201)
                .body("availableStock", equalTo(INITIAL_STOCK))
                .body("reservedStock",  equalTo(0));
    }

    @Test
    @Order(2)
    @DisplayName("CORE: 100 concurrent threads buy 1 unit each — exactly 10 succeed, 90 fail")
    void flashSaleSimulation_100Threads_exactlyStockCountSucceed() throws Exception {
        // This test is the entire reason the double-locking strategy exists.
        // Without the Redis lock + pessimistic DB lock, some subset of the
        // 100 threads would all read stock=10, all pass the availability check,
        // and all decrement — resulting in stock=-90 and 100 successful "orders"
        // for 10 physical items.

        int totalThreads = 100;
        AtomicInteger successCount  = new AtomicInteger(0);
        AtomicInteger conflictCount = new AtomicInteger(0);  // 409 Insufficient Stock
        AtomicInteger errorCount    = new AtomicInteger(0);  // 5xx or unexpected

        // CountDownLatch pattern ensures all threads attempt to reserve
        // simultaneously, not sequentially. This maximizes contention and
        // is the only way to reliably reproduce the race condition this
        // test is designed to catch.
        CountDownLatch readyLatch  = new CountDownLatch(totalThreads);
        CountDownLatch startLatch  = new CountDownLatch(1);
        CountDownLatch finishLatch = new CountDownLatch(totalThreads);

        ExecutorService executor = Executors.newFixedThreadPool(totalThreads);
        List<Future<?>> futures  = new ArrayList<>();

        for (int i = 0; i < totalThreads; i++) {
            // Each thread gets a unique orderId — idempotency is per-order,
            // so 100 different orderIds means 100 independent attempts.
            final String orderId = UUID.randomUUID().toString();

            futures.add(executor.submit(() -> {
                readyLatch.countDown();
                try {
                    // All threads block here until the main thread fires startLatch.
                    // This synchronization is what makes all 100 threads start
                    // simultaneously rather than staggered over ~100ms.
                    startLatch.await();

                    ReserveStockRequest request = new ReserveStockRequest(
                            TEST_PRODUCT_ID, 1, orderId);

                    int statusCode = given()
                            .contentType(ContentType.JSON)
                            .header("Authorization", SERVICE_JWT)
                            .body(request)
                            .when()
                            .post("/api/v1/inventory/reserve")
                            .then()
                            .extract()
                            .statusCode();

                    if      (statusCode == 200) successCount.incrementAndGet();
                    else if (statusCode == 409) conflictCount.incrementAndGet();
                    else                        errorCount.incrementAndGet();

                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    errorCount.incrementAndGet();
                } finally {
                    finishLatch.countDown();
                }
            }));
        }

        // Wait for all threads to reach the start line, then fire
        assertThat(readyLatch.await(10, TimeUnit.SECONDS))
                .as("All threads should be ready within 10 seconds")
                .isTrue();

        startLatch.countDown(); // ALL 100 THREADS START SIMULTANEOUSLY

        // Wait up to 60 seconds for all threads to finish
        assertThat(finishLatch.await(60, TimeUnit.SECONDS))
                .as("All threads should complete within 60 seconds")
                .isTrue();

        executor.shutdown();

        // ── CRITICAL ASSERTIONS ────────────────────────────────────────────────
        // These assertions are the proof that locking is correct.
        // If any fail, there is an oversell bug in the locking implementation.

        assertThat(errorCount.get())
                .as("No requests should return 5xx errors")
                .isZero();

        assertThat(successCount.get())
                .as("EXACTLY 10 reservations should succeed — no more, no less")
                .isEqualTo(INITIAL_STOCK);

        assertThat(conflictCount.get())
                .as("Exactly 90 threads should receive 409 Insufficient Stock")
                .isEqualTo(totalThreads - INITIAL_STOCK);

        // Verify the final DB state: available=0, reserved=10
        InventoryDto finalState = given()
                .when()
                .get("/api/v1/inventory/" + TEST_PRODUCT_ID)
                .then()
                .statusCode(200)
                .extract()
                .as(InventoryDto.class);

        assertThat(finalState.availableStock())
                .as("Available stock must be exactly 0 after selling all units")
                .isZero();

        assertThat(finalState.reservedStock())
                .as("Reserved stock must be exactly 10 (all units reserved by 10 winners)")
                .isEqualTo(INITIAL_STOCK);

        System.out.printf(
                "%nFlash Sale Results — Success: %d | Conflict (out of stock): %d | Errors: %d%n",
                successCount.get(), conflictCount.get(), errorCount.get());
    }

    @Test
    @Order(3)
    @DisplayName("releaseStock: releasing 5 reserved units makes them available again")
    void releaseStock_releasedUnitsBecomePurchasable() {
        // Release 5 of the 10 reserved units back to available
        given()
                .contentType(ContentType.JSON)
                .header("Authorization", SERVICE_JWT)
                .queryParam("quantity", 5)
                .when()
                .post("/api/v1/inventory/" + TEST_PRODUCT_ID + "/release")
                .then()
                .statusCode(200)
                .body("availableStock", equalTo(5))
                .body("reservedStock",  equalTo(5));
    }

    @Test
    @Order(4)
    @DisplayName("confirmStock: confirming 5 reserved units reduces total stock permanently")
    void confirmStock_confirmedUnitsReduceTotalStock() {
        // Confirm the remaining 5 reserved units as sold
        given()
                .contentType(ContentType.JSON)
                .header("Authorization", SERVICE_JWT)
                .queryParam("quantity", 5)
                .when()
                .post("/api/v1/inventory/" + TEST_PRODUCT_ID + "/confirm")
                .then()
                .statusCode(200)
                .body("reservedStock", equalTo(0))
                .body("totalStock",    equalTo(5));  // 10 original - 5 sold = 5
    }

    @Test
    @Order(5)
    @DisplayName("addStock: admin restock increases available and total")
    void addStock_adminRestock_increasesAvailableStock() {
        // Admin adds 20 more units
        given()
                .contentType(ContentType.JSON)
                .header("Authorization", ADMIN_JWT)
                .body(new com.flashcore.inventory.dto.StockUpdateRequest(20))
                .when()
                .put("/api/v1/inventory/" + TEST_PRODUCT_ID + "/add-stock")
                .then()
                .statusCode(200)
                // 5 available from before + 20 added = 25
                .body("availableStock", equalTo(25))
                .body("totalStock",     equalTo(25));
    }

    @Test
    @Order(6)
    @DisplayName("Reserve beyond available stock — returns 409 with problem detail")
    void reserveStock_beyondAvailableStock_returns409WithDetail() {
        given()
                .contentType(ContentType.JSON)
                .header("Authorization", SERVICE_JWT)
                .body(new ReserveStockRequest(TEST_PRODUCT_ID, 999, "order-overflow"))
                .when()
                .post("/api/v1/inventory/reserve")
                .then()
                .statusCode(409)
                .body("title",     equalTo("Insufficient Stock"))
                .body("productId", equalTo(TEST_PRODUCT_ID.intValue()))
                .body("requested", equalTo(999));
    }
}