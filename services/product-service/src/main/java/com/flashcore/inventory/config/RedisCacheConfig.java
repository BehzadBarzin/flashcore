package com.flashcore.inventory.config;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.jsontype.impl.LaissezFaireSubTypeValidator;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.redisson.api.RedissonClient;
import org.redisson.spring.cache.CacheConfig;
import org.redisson.spring.cache.RedissonSpringCacheManager;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Configuration
@EnableCaching
public class RedisCacheConfig {

    // Cache name constants — using constants prevents typos across
    // @Cacheable/@CacheEvict annotations and config keys.
    // A typo in a cache name silently creates a new cache with default settings
    // instead of throwing an error.
    public static final String CACHE_PRODUCT         = "product";
    public static final String CACHE_PRODUCT_PAGE    = "product-page";
    public static final String CACHE_FLASH_SALE_LIST = "flash-sale-list";
    public static final String CACHE_SEARCH          = "product-search";

    @Bean
    public CacheManager cacheManager(RedissonClient redissonClient) {
        Map<String, CacheConfig> config = new HashMap<>();

        // Individual product cache: long TTL because product data changes rarely.
        // TTL = 30 minutes. After expiry, next read triggers a cache-aside miss.
        // maxIdleTime = 10 minutes: if a product hasn't been accessed in 10 minutes
        // (no traffic), evict it early to free Redis memory.
        config.put(CACHE_PRODUCT, new CacheConfig(
                TimeUnit.MINUTES.toMillis(30),  // time-to-live
                TimeUnit.MINUTES.toMillis(10)   // max idle time
        ));

        // Product listing pages: shorter TTL because the page includes
        // flash-sale pricing which changes frequently. Stale list pages
        // showing wrong prices is a business problem.
        config.put(CACHE_PRODUCT_PAGE, new CacheConfig(
                TimeUnit.MINUTES.toMillis(5),
                TimeUnit.MINUTES.toMillis(2)
        ));

        // Flash sale product list: very short TTL.
        // During a sale, inventory changes every second. 30-second-stale
        // data is acceptable (the real inventory count is in inventory-service),
        // but a 5-minute stale sale list showing ended sales is not acceptable.
        config.put(CACHE_FLASH_SALE_LIST, new CacheConfig(
                TimeUnit.SECONDS.toMillis(30),
                TimeUnit.SECONDS.toMillis(15)
        ));

        // Search results: medium TTL. Search is expensive (GIN index lookup +
        // relevance scoring). New products are added infrequently enough that
        // 2-minute stale search results are acceptable.
        config.put(CACHE_SEARCH, new CacheConfig(
                TimeUnit.MINUTES.toMillis(2),
                TimeUnit.MINUTES.toMillis(1)
        ));

        // RedissonSpringCacheManager is Redisson's implementation of Spring's
        // CacheManager interface. It uses Redisson's built-in serialization
        // (Jackson by default) and supports per-cache TTL — which Spring's own
        // RedisCacheManager requires more boilerplate to configure.
        return new RedissonSpringCacheManager(redissonClient, config);
    }

    // ObjectMapper configured for Redis serialization.
    // GenericJackson2JsonRedisSerializer stores the full class name as a
    // JSON field ("@class") so that deserialization knows which class to
    // instantiate. Without this, deserializing List<ProductDto> returns
    // List<LinkedHashMap> — you get a ClassCastException at runtime.
    //
    // Why not JdkSerializationRedisSerializer?
    // Java serialization embeds the serialVersionUID and full class path.
    // If you rename a class or change a field, all cached values become
    // undeserializable — you get mysterious ClassNotFoundException on cache hits.
    // JSON is resilient to field additions (new fields are ignored) and
    // class renames (you can configure a MixIn).
    @Bean
    public ObjectMapper redisObjectMapper() {
        ObjectMapper mapper = new ObjectMapper();
        // JavaTimeModule handles Java 8+ time types (Instant, LocalDate, etc.).
        // Without this, Jackson serializes Instant as a long [stackoverflow](<https://stackoverflow.com/questions/74335971/execute-onceperrequestfilter-before-jwtauthenticationfilter>) array
        // instead of an ISO-8601 string, breaking human readability in Redis.
        mapper.registerModule(new JavaTimeModule());
        mapper.activateDefaultTyping(
                LaissezFaireSubTypeValidator.instance,
                ObjectMapper.DefaultTyping.NON_FINAL,
                JsonTypeInfo.As.PROPERTY
        );
        return mapper;
    }
}