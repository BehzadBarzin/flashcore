package com.flashcore.inventory.repository;

import com.flashcore.inventory.domain.Product;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

// @DataJpaTest loads ONLY the JPA slice: entities, repositories,
// Hibernate, and a DataSource. It does NOT load controllers, services,
// security config, or cache config. This makes it fast (~3 seconds vs
// 15+ seconds for @SpringBootTest).
//
// @AutoConfigureTestDatabase(replace = NONE) prevents Spring from
// replacing our Testcontainer PostgreSQL with H2 in-memory.
// H2 would fail on PostgreSQL-specific syntax (tsvector, GIN indexes,
// SEQUENCE with allocationSize) — we need the real database.
@DataJpaTest
@Testcontainers
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ProductRepositoryTest {

    // @Container + static = one container for all tests in this class.
    // Testcontainers starts a Docker container for each @Container field.
    // Static = reusable container (not re-created per test method) —
    // saves ~2 seconds per test. The container is cleaned between tests
    // via @BeforeEach data setup.
    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16")
            .withDatabaseName("product_test")
            .withUsername("test")
            .withPassword("test");

    // @DynamicPropertySource injects the container's dynamic URL/port
    // into Spring's Environment BEFORE the ApplicationContext starts.
    // Without this, Spring would try to connect to localhost:5432 (which
    // doesn't exist in CI) instead of the Testcontainer's random port.
    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        // Disable Vault and Consul for repository tests — they only need a DB
        registry.add("spring.cloud.vault.enabled", () -> "false");
        registry.add("spring.cloud.consul.enabled", () -> "false");
    }

    @Autowired
    private ProductRepository productRepository;

    @BeforeEach
    void setUp() {
        productRepository.deleteAll();
        seedProducts();
    }

    @Test
    @DisplayName("findActiveByCategoryId: returns only active products in category, sorted by price")
    void findActiveByCategoryId_returnsActiveProductsSortedByPrice() {
        Page<Product> result = productRepository.findActiveByCategoryId(
                1L, PageRequest.of(0, 10));

        assertThat(result.getContent()).hasSize(2);
        assertThat(result.getContent().get(0).getPrice())
                .isLessThanOrEqualTo(result.getContent().get(1).getPrice());
        // Inactive products must not appear
        assertThat(result.getContent())
                .extracting(Product::isActive)
                .containsOnly(true);
    }

    @Test
    @DisplayName("searchByFullText: GIN index returns ranked results for matching query")
    void searchByFullText_matchingQuery_returnsRankedResults() {
        // "running shoes" matches products with name/description containing
        // stemmed forms: "run", "shoe". The trigger populates search_vector
        // on insert (Liquibase migration created the trigger before test data).
        Page<Product> result = productRepository.searchByFullText(
                "running shoes", PageRequest.of(0, 10));

        assertThat(result.getContent()).isNotEmpty();
        // Products with "running" in the NAME should rank higher than
        // those with it only in the description (setweight 'A' vs 'B').
        // We verify at least the first result contains "running" in the name.
        assertThat(result.getContent().get(0).getName().toLowerCase())
                .containsIgnoringCase("running");
    }

    @Test
    @DisplayName("searchByFullText: no results for unrelated query")
    void searchByFullText_noMatch_returnsEmptyPage() {
        Page<Product> result = productRepository.searchByFullText(
                "quantum entanglement bicycle", PageRequest.of(0, 10));

        assertThat(result.getContent()).isEmpty();
        assertThat(result.getTotalElements()).isZero();
    }

    @Test
    @DisplayName("findByFlashSaleProducts: returns only products with active flash sale")
    void findActiveFlashSaleProducts_returnsOnlyFlashSaleProducts() {
        Page<Product> result = productRepository.findActiveFlashSaleProducts(
                PageRequest.of(0, 10));

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).isFlashSaleActive()).isTrue();
    }

    @Test
    @DisplayName("existsBySku: returns true for existing SKU, false for unknown")
    void existsBySku_existingAndMissing() {
        assertThat(productRepository.existsBySku("SHOE-RUN-001")).isTrue();
        assertThat(productRepository.existsBySku("NONEXISTENT-SKU")).isFalse();
    }

    private void seedProducts() {
        // Product 1: active, category 1, has "running" in name (search rank A)
        Product p1 = Product.builder()
                .name("Nike Running Shoes")
                .description("High performance road running footwear")
                .sku("SHOE-RUN-001")
                .price(new BigDecimal("89.99"))
                .categoryId(1L)
                .active(true)
                .version(0L)
                .build();

        // Product 2: active, category 1, more expensive
        Product p2 = Product.builder()
                .name("Adidas Trail Shoes")
                .description("Off-road running and trail shoes")
                .sku("SHOE-TRL-001")
                .price(new BigDecimal("119.99"))
                .categoryId(1L)
                .active(true)
                .version(0L)
                .build();

        // Product 3: INACTIVE — must not appear in active queries
        Product p3 = Product.builder()
                .name("Discontinued Shoe")
                .description("An old running shoe model")
                .sku("SHOE-OLD-001")
                .price(new BigDecimal("59.99"))
                .categoryId(1L)
                .active(false)
                .version(0L)
                .build();

        // Product 4: flash sale active — must appear in flash sale query
        Product p4 = Product.builder()
                .name("Flash Sale Jacket")
                .description("Limited time jacket deal")
                .sku("JCKT-SALE-001")
                .price(new BigDecimal("199.99"))
                .flashSalePrice(new BigDecimal("99.99"))
                .flashSaleActive(true)
                .categoryId(2L)
                .active(true)
                .version(0L)
                .build();

        productRepository.saveAll(java.util.List.of(p1, p2, p3, p4));
    }
}