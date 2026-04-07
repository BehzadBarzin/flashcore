// repository/SaleEventRepositoryCustom.java
package com.flashcore.analytics.repository;

import com.flashcore.analytics.dto.GlobalStatDto;
import com.flashcore.analytics.dto.SaleStatDto;
import com.flashcore.analytics.dto.TopProductDto;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

// Segregating the custom interface from the Spring Data interface makes
// the Impl class testable independently — you can mock SaleEventRepositoryCustom
// without needing a full MongoRepository mock.
public interface SaleEventRepositoryCustom {

    Optional<SaleStatDto> aggregateProductStats(String productId, Instant fromTime);

    GlobalStatDto aggregateGlobalStats(Instant fromTime);

    List<TopProductDto> findTopProductsByRevenue(Instant fromTime, int limit);
}