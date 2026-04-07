// repository/SaleEventRepository.java
package com.flashcore.analytics.repository;

import com.flashcore.analytics.domain.SaleEventDocument;
import com.flashcore.analytics.dto.SaleStatDto;
import com.flashcore.analytics.dto.GlobalStatDto;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

// MongoRepository<T, ID> provides: save, findById, findAll, delete, count.
// The generic parameter String is the @Id field type.
// Custom methods defined here that follow Spring Data naming conventions
// are auto-implemented: findByProductIdAndCreatedAtAfter → generates the query.
// Aggregation pipeline methods go in SaleEventRepositoryCustom + Impl.
public interface SaleEventRepository
        extends MongoRepository<SaleEventDocument, String>, SaleEventRepositoryCustom {

    // Spring Data derives: db.sale_events.find({productId: X, createdAt: {$gt: Y}})
    // The compound index (productId, createdAt) covers this query exactly.
    List<SaleEventDocument> findByProductIdAndCreatedAtAfter(
            String productId, Instant after);

    // Used by the DLT replay handler to detect whether an event was already
    // processed (at-least-once delivery means duplicates are possible).
    Optional<SaleEventDocument> findByOrderId(String orderId);
}