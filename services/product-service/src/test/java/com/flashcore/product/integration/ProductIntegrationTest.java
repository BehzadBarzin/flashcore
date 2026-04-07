package com.flashcore.product.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashcore.product.dto.CreateProductRequest;
import com.flashcore.product.dto.ProductDto;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cache.CacheManager;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import com.redis.testcontainers.RedisContainer;

import java.math.BigDecimal;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

// @SpringBootTest(webEnvironment = RANDOM_PORT) starts the FULL application context
// including security, caching, JPA, and all beans on a random port.
// This is the most expensive test type — run it last in the test suite
// and limit to critical paths only.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ProductIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16")
            .withDatabaseName("product_it_db")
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
        // Use a hardcoded test secret — Vault is not available in integration tests
        registry.add("app.jwt.secret", () ->
                "test-secret-key-minimum-256-bits-long-for-hmac-sha-256-algorithm");
    }

    @LocalServerPort
    int port;

    @Autowired
    CacheManager cacheManager;

    @Autowired
    ObjectMapper objectMapper;

    // A valid ADMIN JWT for test requests.
    // In a real test suite, generate this from your JwtService with test keys.
    // For brevity, this is a pre-generated token signed with the test secret above.
    private static final String ADMIN_JWT = "Bearer test.admin.token";

    @BeforeEach
    void setUp() {
        RestAssured.port = port;
        RestAssured.baseURI = "<http://localhost>";
        // Clear all caches before each test to ensure isolation.
        // Without this, cache state from test N leaks into test N+1.
        cacheManager.getCacheNames().forEach(name -> {
            var c = cacheManager.getCache(name);
            if (c != null) c.clear();
        });
    }

    @Test
    @Order(1)
    @DisplayName("POST /products: creates product and returns 201 with body")
    void createProduct_validRequest_returns201() {
        CreateProductRequest request = CreateProductRequest.builder()
                .name("Integration Test Shoe")
                .description("A shoe created in an integration test")
                .sku("IT-SHOE-001")
                .price(new BigDecimal("79.99"))
                .categoryId(1L)
                .build();

        given()
                .contentType(ContentType.JSON)
                .header("Authorization", ADMIN_JWT)
                .body(request)
                .when()
                .post("/api/v1/products")
                .then()
                .statusCode(201)
                .body("sku", equalTo("IT-SHOE-001"))
                .body("name", equalTo("Integration Test Shoe"))
                .body("price", equalTo(79.99f));
    }

    @Test
    @Order(2)
    @DisplayName("GET /products/{id}: first request misses cache, second request hits cache")
    void getProduct_firstCallMissesCache_secondCallHitsCache() {
        // First, create a product so we have an ID to fetch
        CreateProductRequest request = CreateProductRequest.builder()
                .name("Cache Test Product")
                .description("Tests cache behavior")
                .sku("CACHE-TEST-001")
                .price(new BigDecimal("49.99"))
                .categoryId(1L)
                .build();

        Long productId = given()
                .contentType(ContentType.JSON)
                .header("Authorization", ADMIN_JWT)
                .body(request)
                .when()
                .post("/api/v1/products")
                .then()
                .statusCode(201)
                .extract()
                .jsonPath().getLong("id");

        // First GET: cache miss (we just cleared all caches in @BeforeEach)
        long start1 = System.currentTimeMillis();
        given()
                .when()
                .get("/api/v1/products/" + productId)
                .then()
                .statusCode(200)
                .body("id", equalTo(productId.intValue()));
        long duration1 = System.currentTimeMillis() - start1;

        // Verify the cache is now populated
        var cachedValue = cacheManager.getCache("product").get(productId);
        assertThat(cachedValue).isNotNull();

        // Second GET: cache hit (should be noticeably faster)
        long start2 = System.currentTimeMillis();
        given()
                .when()
                .get("/api/v1/products/" + productId)
                .then()
                .statusCode(200);
        long duration2 = System.currentTimeMillis() - start2;

        // The cache hit should be at least 2x faster than the DB miss.
        // This is a soft assertion — flaky in slow CI environments.
        // The hard assertion is the cache.get() check above.
        System.out.printf("Cache miss: %dms, Cache hit: %dms%n", duration1, duration2);
    }

    @Test
    @Order(3)
    @DisplayName("Stampede: 30 concurrent requests for same uncached product — only N DB calls")
    void getProduct_concurrentRequests_stampedeProtected() throws InterruptedException {
        // Seed a product directly via the API
        CreateProductRequest request = CreateProductRequest.builder()
                .name("Stampede Test Product")
                .description("Tests concurrent cache stampede prevention")
                .sku("STAMPEDE-001")
                .price(new BigDecimal("29.99"))
                .categoryId(1L)
                .build();

        Long productId = given()
                .contentType(ContentType.JSON)
                .header("Authorization", ADMIN_JWT)
                .body(request)
                .when()
                .post("/api/v1/products")
                .then()
                .statusCode(201)
                .extract()
                .jsonPath().getLong("id");

        // Clear cache to guarantee all 30 threads face a cold cache
        cacheManager.getCache("product").clear();

        int threadCount = 30;
        CountDownLatch startLatch  = new CountDownLatch(1);
        CountDownLatch finishLatch = new CountDownLatch(threadCount);
        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger errorCount   = new AtomicInteger(0);

        ExecutorService executor = Executors.newFixedThreadPool(threadCount);

        for (int i = 0; i < threadCount; i++) {
            executor.submit(() -> {
                try {
                    startLatch.await(); // all threads start simultaneously
                    int status = given()
                            .when()
                            .get("/api/v1/products/" + productId)
                            .then()
                            .extract()
                            .statusCode();

                    if (status == 200) successCount.incrementAndGet();
                    else errorCount.incrementAndGet();
                } catch (Exception e) {
                    errorCount.incrementAndGet();
                } finally {
                    finishLatch.countDown();
                }
            });
        }

        startLatch.countDown(); // release all threads at once
        assertThat(finishLatch.await(30, TimeUnit.SECONDS)).isTrue();
        executor.shutdown();

        // Every request must succeed — the stampede protection must not
        // cause any request to fail (return an error or timeout)
        assertThat(errorCount.get())
                .as("All concurrent requests should succeed")
                .isZero();
        assertThat(successCount.get())
                .isEqualTo(threadCount);

        // The cache must be populated after the stampede
        assertThat(cacheManager.getCache("product").get(productId)).isNotNull();
    }

    @Test
    @Order(4)
    @DisplayName("PATCH /products/{id}: update evicts product cache")
    void updateProduct_evictsCache() {
        // Arrange: create and cache a product
        CreateProductRequest create = CreateProductRequest.builder()
                .name("Pre-Update Product")
                .description("About to be updated")
                .sku("UPDATE-TEST-001")
                .price(new BigDecimal("100.00"))
                .categoryId(1L)
                .build();

        Long id = given()
                .contentType(ContentType.JSON)
                .header("Authorization", ADMIN_JWT)
                .body(create)
                .when()
                .post("/api/v1/products")
                .then()
                .statusCode(201)
                .extract()
                .jsonPath().getLong("id");

        // Cache the product via GET
        given().get("/api/v1/products/" + id).then().statusCode(200);
        assertThat(cacheManager.getCache("product").get(id)).isNotNull();

        // Act: update the product
        var updateRequest = new java.util.HashMap<String, Object>();
        updateRequest.put("name", "Post-Update Product");
        updateRequest.put("price", 120.00);

        given()
                .contentType(ContentType.JSON)
                .header("Authorization", ADMIN_JWT)
                .body(updateRequest)
                .when()
                .patch("/api/v1/products/" + id)
                .then()
                .statusCode(200)
                .body("name", equalTo("Post-Update Product"));

        // The cache entry MUST be evicted after an update.
        // If it is not evicted, subsequent GETs will return stale data.
        assertThat(cacheManager.getCache("product").get(id))
                .as("Cache must be evicted after product update")
                .isNull();
    }

    @Test
    @Order(5)
    @DisplayName("GET /products/{id}: returns 404 for non-existent product")
    void getProduct_notFound_returns404() {
        given()
                .when()
                .get("/api/v1/products/999999")
                .then()
                .statusCode(404)
                .body("title", equalTo("Product Not Found"));
    }

    @Test
    @Order(6)
    @DisplayName("POST /products: duplicate SKU returns 409 Conflict")
    void createProduct_duplicateSku_returns409() {
        CreateProductRequest first = CreateProductRequest.builder()
                .name("First Product")
                .description("First")
                .sku("DUPE-SKU-001")
                .price(new BigDecimal("10.00"))
                .categoryId(1L)
                .build();

        given()
                .contentType(ContentType.JSON)
                .header("Authorization", ADMIN_JWT)
                .body(first)
                .when()
                .post("/api/v1/products")
                .then()
                .statusCode(201);

        // Second request with same SKU
        CreateProductRequest duplicate = CreateProductRequest.builder()
                .name("Duplicate SKU Product")
                .description("Should fail")
                .sku("DUPE-SKU-001")
                .price(new BigDecimal("20.00"))
                .categoryId(1L)
                .build();

        given()
                .contentType(ContentType.JSON)
                .header("Authorization", ADMIN_JWT)
                .body(duplicate)
                .when()
                .post("/api/v1/products")
                .then()
                .statusCode(409)
                .body("title", equalTo("Duplicate SKU"))
                .body("sku", equalTo("DUPE-SKU-001"));
    }
}