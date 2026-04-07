// repository/SaleEventRepositoryImpl.java
package com.flashcore.analytics.repository;

import com.flashcore.analytics.dto.GlobalStatDto;
import com.flashcore.analytics.dto.SaleStatDto;
import com.flashcore.analytics.dto.TopProductDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.*;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
@Slf4j
public class SaleEventRepositoryImpl implements SaleEventRepositoryCustom {

    private final MongoTemplate mongoTemplate;

    // ─────────────────────────────────────────────────────────────────
    // PRODUCT-LEVEL AGGREGATION
    //
    // Pipeline stages (executed left to right):
    //
    // Stage 1 — $match: { productId: X, createdAt: { $gte: fromTime }, status: "COMPLETED" }
    //   Filters documents BEFORE the $group stage. MongoDB can satisfy this
    //   entirely from the compound index (productId, createdAt, status), reading
    //   only index pages rather than all document pages. This is called an
    //   "index-covered" match stage and is the most important performance optimization
    //   in any aggregation pipeline.
    //
    // Stage 2 — $group: { _id: "$productId", unitsSold: { $sum: "$quantity" }, ... }
    //   Collapses all matched documents into a single result document.
    //   $sum accumulates the field across all matching documents.
    //   $first picks the first value for fields that are constant across the group
    //   (like productName). Using $first is correct here because all events for a
    //   given productId share the same productName.
    //
    // No $sort needed — we collapse to a single document per product.
    // ─────────────────────────────────────────────────────────────────
    @Override
    public Optional<SaleStatDto> aggregateProductStats(String productId, Instant fromTime) {

        // MatchOperation applies the WHERE clause.
        // Criteria.where().is() generates { field: value } (equality match).
        // Criteria.gte() generates { field: { $gte: value } }.
        // Instant is serialized as BSON Date automatically by Spring Data.
        MatchOperation matchStage = Aggregation.match(
                Criteria.where("productId").is(productId)
                        .and("createdAt").gte(fromTime)
                        .and("status").is("COMPLETED")
        );

        // GroupOperation collapses documents.
        // .sum("quantity")  → { $sum: "$quantity" }
        // .first("productName") → { $first: "$productName" }
        // The group key is "productId" (the value, not a literal string).
        GroupOperation groupStage = Aggregation.group("productId")
                .sum("quantity").as("unitsSold")
                .sum("totalPriceCents").as("totalPriceCents")
                .count().as("orderCount")
                .first("productName").as("productName");

        // ProjectionOperation reshapes the output document.
        // We rename _id (the group key) back to productId and
        // compute revenue by converting cents to dollars.
        // The computed field uses a SpEL expression via AggregationExpression.
        ProjectionOperation projectStage = Aggregation.project()
                .and("_id").as("productId")
                .and("productName").as("productName")
                .and("unitsSold").as("unitsSold")
                .and("orderCount").as("orderCount")
                // Divide totalPriceCents by 100 to get dollars.
                // ArithmeticOperators.valueOf is the Spring Data abstraction for $divide.
                .andExpression("totalPriceCents / 100.0").as("revenue");

        Aggregation pipeline = Aggregation.newAggregation(
                matchStage, groupStage, projectStage
        );

        // mongoTemplate.aggregate executes the pipeline and maps results to SaleStatDto.
        // The second parameter "sale_events" is the collection name.
        // AggregationResults<T>.getMappedResults() returns List<T>;
        // an empty list means the match stage found no documents (no sales yet).
        AggregationResults<SaleStatDto> results = mongoTemplate.aggregate(
                pipeline, "sale_events", SaleStatDto.class
        );

        List<SaleStatDto> mapped = results.getMappedResults();
        if (mapped.isEmpty()) {
            return Optional.empty();
        }

        SaleStatDto dto = mapped.get(0);
        dto.setSnapshotAt(Instant.now());
        return Optional.of(dto);
    }

    // ─────────────────────────────────────────────────────────────────
    // GLOBAL AGGREGATION
    //
    // Pipeline stages:
    //
    // Stage 1 — $match: time window + status filter
    //   NOTE: Without a product_id filter, the compound index (productId, createdAt)
    //   cannot be used efficiently for this query. We have a separate single-field
    //   index on createdAt for global aggregations. In production, consider a
    //   dedicated time-series collection for global aggregations.
    //
    // Stage 2 — $group: collapse everything into one global document
    //
    // Stage 3 — separate pipeline for top products using $group by productId
    //   We run this as a second aggregation rather than a $facet stage because
    //   $facet keeps all input documents in memory for each sub-pipeline, which
    //   at high document count causes memory pressure. Two lean pipelines are
    //   better than one $facet at scale.
    // ─────────────────────────────────────────────────────────────────
    @Override
    public GlobalStatDto aggregateGlobalStats(Instant fromTime) {

        MatchOperation matchStage = Aggregation.match(
                Criteria.where("createdAt").gte(fromTime)
                        .and("status").is("COMPLETED")
        );

        GroupOperation groupStage = Aggregation.group()
                // Passing no field to group() means group ALL documents into one.
                // Equivalent to SQL: GROUP BY 1 (a constant).
                .count().as("totalOrders")
                .sum("totalPriceCents").as("totalPriceCents");

        ProjectionOperation projectStage = Aggregation.project()
                .and("totalOrders").as("totalOrders")
                .andExpression("totalPriceCents / 100.0").as("totalRevenue");

        Aggregation globalPipeline = Aggregation.newAggregation(
                matchStage, groupStage, projectStage
        );

        AggregationResults<Document> globalResults = mongoTemplate.aggregate(
                globalPipeline, "sale_events", Document.class
        );

        long totalOrders = 0;
        double totalRevenue = 0.0;
        List<Document> globalMapped = globalResults.getMappedResults();
        if (!globalMapped.isEmpty()) {
            Document doc = globalMapped.get(0);
            totalOrders  = doc.getLong("totalOrders");
            totalRevenue = doc.getDouble("totalRevenue");
        }

        List<TopProductDto> topProducts = findTopProductsByRevenue(fromTime, 10);

        return GlobalStatDto.builder()
                .totalOrders(totalOrders)
                .totalRevenue(totalRevenue)
                .snapshotAt(Instant.now())
                .topProducts(topProducts)
                .build();
    }

    // ─────────────────────────────────────────────────────────────────
    // TOP PRODUCTS BY REVENUE
    //
    // Pipeline: $match → $group by productId → $sort by revenue DESC → $limit
    //
    // Why $sort before $limit?
    //   $sort + $limit is a special MongoDB optimization: when these two stages
    //   appear consecutively, MongoDB maintains an in-memory top-N priority queue
    //   rather than sorting the entire result set. At 10 products to return from
    //   1,000 unique products, this avoids sorting 990 documents you never use.
    // ─────────────────────────────────────────────────────────────────
    @Override
    public List<TopProductDto> findTopProductsByRevenue(Instant fromTime, int limit) {

        MatchOperation matchStage = Aggregation.match(
                Criteria.where("createdAt").gte(fromTime)
                        .and("status").is("COMPLETED")
        );

        GroupOperation groupStage = Aggregation.group("productId")
                .sum("quantity").as("unitsSold")
                .sum("totalPriceCents").as("totalPriceCents")
                .first("productName").as("productName");

        // SortOperation sorts the grouped results by totalPriceCents descending.
        // We sort on cents (long) rather than computed dollars (double) to avoid
        // floating-point comparison issues in the sort comparator.
        SortOperation sortStage = Aggregation.sort(
                Sort.by(Sort.Direction.DESC, "totalPriceCents")
        );

        LimitOperation limitStage = Aggregation.limit(limit);

        ProjectionOperation projectStage = Aggregation.project()
                .and("_id").as("productId")
                .and("productName").as("productName")
                .and("unitsSold").as("unitsSold")
                .andExpression("totalPriceCents / 100.0").as("revenue");

        Aggregation pipeline = Aggregation.newAggregation(
                matchStage, groupStage, sortStage, limitStage, projectStage
        );

        AggregationResults<TopProductDto> results = mongoTemplate.aggregate(
                pipeline, "sale_events", TopProductDto.class
        );

        return results.getMappedResults();
    }
}