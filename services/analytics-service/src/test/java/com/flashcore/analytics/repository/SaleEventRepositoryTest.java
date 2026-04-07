// test/repository/SaleEventRepositoryTest.java
package com.flashcore.analytics.repository;

import com.flashcore.analytics.domain.SaleEventDocument;
import com.flashcore.analytics.dto.GlobalStatDto;
import com.flashcore.analytics.dto.SaleStatDto;
import com.flashcore.analytics.dto.TopProductDto;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.data.mongo.DataMongoTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;

// @DataMongoTest: loads only the MongoDB slice of the Spring context.
// It configures MongoTemplate, MongoRepository beans, and document scanning,
// but excludes @Service, @Controller, @Component beans. This makes the test
// ~3x faster than @SpringBootTest because it skips gRPC, Kafka, and WebSocket setup.
//
// @Import(SaleEventRepositoryImpl.class): @DataMongoTest does not load @Repository
// beans that are NOT MongoRepository extensions. SaleEventRepositoryImpl is a plain
// Spring bean annotated with @Repository — we must import it explicitly.
@DataMongoTest
@Testcontainers
@Import(SaleEventRepositoryImpl.class)
class SaleEventRepositoryTest {

    // @Container starts a real MongoDB 7 Docker container for this test class.
    // Testcontainers manages the Docker lifecycle: start before tests, stop after.
    // Using a real MongoDB engine is critical because aggregation pipeline behavior
    // (index usage, $divide semantics, sorting) is version-dependent.
    // An in-memory MongoDB stub (Flapdoodle) does not reproduce production behavior.
    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:7.0")
            .withReuse(true);
    // withReuse(true) keeps the container alive across test class restarts in the same
    // JVM session (e.g., during development with test-watch mode). This reduces
    // test startup from ~8 seconds to ~200ms for subsequent runs.

    // @DynamicPropertySource injects the container's random port into Spring's
    // application context before beans are initialized. Without this, the
    // MongoClient would try to connect to localhost:27017 (not the container).
    @DynamicPropertySource
    static void mongoProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", mongoDBContainer::getReplicaSetUrl);
    }

    @Autowired
    private SaleEventRepository saleEventRepository;

    private final Instant baseTime = Instant.now().minus(10, ChronoUnit.MINUTES);

    @BeforeEach
    void seedData() {
        // Seed 5 COMPLETED sale events across 2 products.
        // Product P42: 3 orders, 5 units total, 9997 cents (≈$99.97)
        // Product P99: 2 orders, 2 units total, 3998 cents (≈$39.98)
        saleEventRepository.saveAll(List.of(
                buildEvent("o1", "P42", "Flash Widget", 2, 3998L),  // $39.98
                buildEvent("o2", "P42", "Flash Widget", 2, 3998L),  // $39.98
                buildEvent("o3", "P42", "Flash Widget", 1, 2001L),  // $20.01
                buildEvent("o4", "P99", "Budget Gadget", 1, 1999L), // $19.99
                buildEvent("o5", "P99", "Budget Gadget", 1, 1999L)  // $19.99
        ));
    }

    @AfterEach
    void cleanUp() {
        // Wipe the collection between tests so state doesn't bleed across.
        // withReuse(true) means the container persists, but the collection must not.
        saleEventRepository.deleteAll();
    }

    @Test
    void aggregateProductStats_shouldReturnCorrectTotalsForP42() {
        Instant fromTime = Instant.now().minus(1, ChronoUnit.HOURS);
        Optional<SaleStatDto> result = saleEventRepository
                .aggregateProductStats("P42", fromTime);

        assertThat(result).isPresent();
        SaleStatDto stats = result.get();

        assertThat(stats.getProductId()).isEqualTo("P42");
        assertThat(stats.getUnitsSold()).isEqualTo(5);     // 2+2+1
        assertThat(stats.getOrderCount()).isEqualTo(3);
        // $39.98 + $39.98 + $20.01 = $99.97 (stored as 9997 cents, returned as dollars)
        assertThat(stats.getRevenue()).isEqualTo(99.97);
        assertThat(stats.getSnapshotAt()).isNotNull();
    }

    @Test
    void aggregateProductStats_whenWindowExcludesAllEvents_shouldReturnEmpty() {
        // fromTime is 1 second ago — all seeded events are 10 minutes old.
        // The $match stage should return zero documents, making the pipeline
        // return an empty result. This tests that the time window filter works.
        Instant fromTime = Instant.now().minus(1, ChronoUnit.SECONDS);

        Optional<SaleStatDto> result = saleEventRepository
                .aggregateProductStats("P42", fromTime);

        assertThat(result).isEmpty();
    }

    @Test
    void aggregateGlobalStats_shouldSumAllProductsAndRankTopProducts() {
        Instant fromTime = Instant.now().minus(1, ChronoUnit.HOURS);
        GlobalStatDto global = saleEventRepository.aggregateGlobalStats(fromTime);

        // Total: 5 orders across both products
        assertThat(global.getTotalOrders()).isEqualTo(5);
        // Total revenue: $99.97 (P42) + $39.98 (P99) = $139.95
        assertThat(global.getTotalRevenue()).isEqualTo(139.95);
        assertThat(global.getSnapshotAt()).isNotNull();

        // Top products ordered by revenue desc: P42 first, P99 second
        assertThat(global.getTopProducts()).hasSize(2);
        assertThat(global.getTopProducts().get(0).getProductId()).isEqualTo("P42");
        assertThat(global.getTopProducts().get(1).getProductId()).isEqualTo("P99");
    }

    @Test
    void findTopProductsByRevenue_shouldReturnOnlyRequestedLimit() {
        Instant fromTime = Instant.now().minus(1, ChronoUnit.HOURS);
        // We have 2 products but request limit=1 — only the top earner should appear.
        List<TopProductDto> top = saleEventRepository
                .findTopProductsByRevenue(fromTime, 1);

        assertThat(top).hasSize(1);
        assertThat(top.get(0).getProductId()).isEqualTo("P42");
        assertThat(top.get(0).getRevenue()).isEqualTo(99.97);
    }

    @Test
    void findByOrderId_shouldReturnPresentForExistingOrder() {
        Optional<SaleEventDocument> found = saleEventRepository.findByOrderId("o1");
        assertThat(found).isPresent();
        assertThat(found.get().getProductId()).isEqualTo("P42");
    }

    @Test
    void findByOrderId_shouldReturnEmptyForNonExistentOrder() {
        Optional<SaleEventDocument> found = saleEventRepository.findByOrderId("no-such-order");
        assertThat(found).isEmpty();
    }

    // ─── Test Data Factory ───────────────────────────────────────────
    private SaleEventDocument buildEvent(
            String orderId, String productId, String productName,
            int qty, long priceCents) {

        return SaleEventDocument.builder()
                .id(orderId)
                .orderId(orderId)
                .userId("user-test")
                .productId(productId)
                .productName(productName)
                .quantity(qty)
                .totalPriceCents(priceCents)
                .status("COMPLETED")
                // Place events in the past so time-window tests have predictable behavior.
                .createdAt(baseTime)
                .build();
    }
}