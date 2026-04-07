package com.flashcore.inventory.repository;

import com.flashcore.inventory.domain.Product;
import jakarta.persistence.QueryHint;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.Optional;

@Repository
public interface ProductRepository extends JpaRepository<Product, Long> {

    // JPQL query (not native SQL) — portable across dialects.
    // The composite index on (category_id, active, price) covers this query:
    // PostgreSQL uses an Index Scan on that index rather than a Seq Scan.
    // @QueryHints with READ_ONLY prevents Hibernate from adding these entities
    // to the first-level (session) cache or tracking them for dirty checking.
    // For read-only queries this reduces memory footprint by ~30%.
    @QueryHints({
            @QueryHint(name = "org.hibernate.readOnly", value = "true")
    })
    @Query("""
        SELECT p FROM Product p
        WHERE p.categoryId = :categoryId
          AND p.active = true
        ORDER BY p.price ASC
        """)
    Page<Product> findActiveByCategoryId(@Param("categoryId") Long categoryId,
                                         Pageable pageable);

    // Flash sale filter — returns only products currently in a flash sale.
    // This query runs at high frequency when the sale is live; the composite
    // index does NOT cover flashSaleActive, so add it to the index if this
    // becomes a bottleneck at scale.
    @QueryHints({
            @QueryHint(name = "org.hibernate.readOnly", value = "true")
    })
    @Query("""
        SELECT p FROM Product p
        WHERE p.flashSaleActive = true
          AND p.active = true
        ORDER BY p.flashSalePrice ASC
        """)
    Page<Product> findActiveFlashSaleProducts(Pageable pageable);

    // Native query required for full-text search because JPQL has no
    // equivalent of the @@ operator or plainto_tsquery().
    // plainto_tsquery() is safer than to_tsquery() for user input:
    // to_tsquery('running & shoes') requires valid tsquery syntax —
    // a user typing "running shoes" would fail. plainto_tsquery() handles
    // plain space-separated words and normalizes them automatically.
    //
    // ts_rank(search_vector, query) scores relevance (0.0 to 1.0) based on
    // term frequency and position weights ('A' > 'B') set by setweight().
    //
    // nativeQuery = true bypasses JPQL parsing. Pagination still works
    // because Spring Data JPA wraps it in a COUNT query automatically —
    // but you MUST provide countQuery explicitly if the native query uses
    // CTEs, DISTINCT, or window functions, because the auto-generated
    // COUNT wrap may fail on complex SQL.
    @QueryHints({
            @QueryHint(name = "org.hibernate.readOnly", value = "true")
    })
    @Query(
            value = """
            SELECT *, ts_rank(search_vector, plainto_tsquery('english', :query)) AS rank
            FROM products
            WHERE active = true
              AND search_vector @@ plainto_tsquery('english', :query)
            ORDER BY rank DESC
            """,
            countQuery = """
            SELECT COUNT(*)
            FROM products
            WHERE active = true
              AND search_vector @@ plainto_tsquery('english', :query)
            """,
            nativeQuery = true
    )
    Page<Product> searchByFullText(@Param("query") String query, Pageable pageable);

    Optional<Product> findBySku(String sku);

    boolean existsBySku(String sku);

    // Price range filter with category scope.
    // Used by the "filter products" feature in the storefront.
    @QueryHints({
            @QueryHint(name = "org.hibernate.readOnly", value = "true")
    })
    @Query("""
        SELECT p FROM Product p
        WHERE p.categoryId = :categoryId
          AND p.active = true
          AND p.price BETWEEN :minPrice AND :maxPrice
        ORDER BY p.price ASC
        """)
    Page<Product> findByCategoryAndPriceRange(@Param("categoryId") Long categoryId,
                                              @Param("minPrice") BigDecimal minPrice,
                                              @Param("maxPrice") BigDecimal maxPrice,
                                              Pageable pageable);
}