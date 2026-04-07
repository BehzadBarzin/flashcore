// domain/SaleEventDocument.java
package com.flashcore.analytics.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

import java.time.Instant;

// @Document maps this class to the MongoDB collection named "sale_events".
// MongoDB creates the collection lazily (on first insert) unless you explicitly
// call mongoTemplate.createCollection(). For production, pre-create collections
// with appropriate options (e.g., capped collections for write-heavy streams).
@Document(collection = "sale_events")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor

// Compound indexes are declared here rather than in a Liquibase changelog because
// MongoDB has no DDL concept — schemas are schema-less and indexes are managed
// by the driver or admin tooling.
//
// Index 1: (productId ASC, createdAt DESC, status ASC) for per-product window queries.
// Index 2: createdAt ASC with TTL — auto-deletes documents after 90 days.
//   TTL indexes must be declared as a single-field @Indexed on the field itself,
//   not as a @CompoundIndex. MongoDB does not support compound TTL indexes.
@CompoundIndexes({
        @CompoundIndex(
                name = "idx_product_time_status",
                def = "{'productId': 1, 'createdAt': -1, 'status': 1}"
        )
})
public class SaleEventDocument {

    // MongoDB uses ObjectId as the default _id type. We use String because
    // the order ID originates from PostgreSQL as a UUID string and we want
    // to correlate back to the order-service without a type conversion.
    @Id
    private String id;

    // @Field allows the MongoDB field name to differ from the Java field name.
    // Here they match, but making it explicit prevents silent breakage if
    // the Java field is renamed during refactoring without updating queries.
    @Field("orderId")
    private String orderId;

    @Field("userId")
    private String userId;

    @Field("productId")
    private String productId;

    @Field("productName")
    private String productName;

    @Field("quantity")
    private int quantity;

    // Store as a long (cents) to avoid floating-point representation errors
    // in aggregations. 1999 = $19.99. When displaying to users, divide by 100.
    // Using double in MongoDB aggregations is safe for sums up to ~2^53, but
    // mixing double and currency in financial records is a code smell — use
    // long/cents as the canonical representation.
    @Field("totalPriceCents")
    private long totalPriceCents;

    @Field("status")
    private String status;

    // Instant is stored as BSON Date (UTC milliseconds since epoch).
    // MongoDB's $match on date ranges is highly optimized when combined
    // with the compound index above.
    // TTL index: documents are auto-deleted 90 days after createdAt.
    @Indexed(expireAfterSeconds = 7_776_000)
    @Field("createdAt")
    private Instant createdAt;

    // W3C traceparent value extracted from the Kafka record header.
    // Stored so that a slow aggregation can be correlated with the originating
    // trace in Tempo when debugging query performance.
    @Field("traceId")
    private String traceId;
}