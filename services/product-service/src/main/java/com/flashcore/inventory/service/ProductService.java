package com.flashcore.inventory.service;

import com.flashcore.inventory.config.RedisCacheConfig;
import com.flashcore.inventory.domain.Product;
import com.flashcore.inventory.dto.*;
import com.flashcore.inventory.exception.DuplicateSkuException;
import com.flashcore.inventory.exception.ProductNotFoundException;
import com.flashcore.inventory.mapper.ProductMapper;
import com.flashcore.inventory.repository.ProductRepository;
import io.micrometer.core.annotation.Timed;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.Caching;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.concurrent.TimeUnit;

@Slf4j
@Service
// @Transactional at class level applies to all public methods as the default.
// Methods that only read data override this with readOnly = true for
// a small but consistent performance win: Hibernate skips dirty-checking on
// read-only transactions (no need to compare entity state at flush time).
@Transactional(readOnly = true)
public class ProductService {

    private final ProductRepository productRepository;
    private final ProductMapper productMapper;
    private final RedissonClient redissonClient;
    private final CacheManager cacheManager;

    // Micrometer counters for business KPIs.
    // These are separate from @Timed (which tracks latency) — counters track
    // volume: how many cache hits vs misses, how many products were created.
    private final Counter cacheHitCounter;
    private final Counter cacheMissCounter;
    private final Counter productCreatedCounter;

    public ProductService(ProductRepository productRepository,
                          ProductMapper productMapper,
                          RedissonClient redissonClient,
                          CacheManager cacheManager,
                          MeterRegistry meterRegistry) {
        this.productRepository = productRepository;
        this.productMapper      = productMapper;
        this.redissonClient     = redissonClient;
        this.cacheManager       = cacheManager;

        // Register metrics at construction time so they appear in Prometheus
        // immediately at 0, not only after the first event.
        // A metric that never appears in Prometheus can't be graphed in Grafana
        // even if it later increments — Grafana needs a baseline scrape.
        this.cacheHitCounter = Counter.builder("product.cache.hits")
                .description("Number of product cache hits")
                .register(meterRegistry);
        this.cacheMissCounter = Counter.builder("product.cache.misses")
                .description("Number of product cache misses")
                .register(meterRegistry);
        this.productCreatedCounter = Counter.builder("product.created.total")
                .description("Total number of products created")
                .register(meterRegistry);
    }

    // ─── READ OPERATIONS ──────────────────────────────────────────────────────

    // @Timed generates a Timer metric named "product.service.getById" with
    // percentile histograms. This differs from a manual MetricsAspect (Chapter 7)
    // in that it only covers this specific method. A MetricsAspect via AOP
    // covers all service methods with one pointcut — less code, but less
    // granular naming. We use @Timed here for important read paths and
    // rely on the MetricsAspect in the order-service for bulk coverage.
    @Timed(value = "product.service.getById", percentiles = {0.5, 0.95, 0.99})
    public ProductDto getProductById(Long id) {
        // @Cacheable works by intercepting this method call via Spring AOP.
        // When cache = CACHE_PRODUCT and key = #id:
        //   1. Spring generates a Redis key: "product::42"
        //   2. Checks Redis for this key
        //   3. HIT → return cached value, method body is NEVER executed
        //   4. MISS → execute method body, store return value in Redis, return it
        //
        // The critical limitation: @Cacheable does NOT prevent a stampede.
        // All threads that miss simultaneously all enter this method body.
        // See getProductByIdWithStampedeProtection() for the safe version.
        return getProductByIdWithStampedeProtection(id);
    }

    // This method implements the full stampede-prevention pattern.
    // It is NOT annotated with @Cacheable because it manages the cache manually.
    // @Cacheable and manual Cache.get/put cannot be mixed safely on the same method.
    private ProductDto getProductByIdWithStampedeProtection(Long id) {
        String cacheKey = "product::" + id;

        // ── First check (outside lock) ────────────────────────────────────────
        // The fast path: the cache is warm, and the vast majority of requests
        // take this path. No locking overhead for cache hits.
        Cache cache = cacheManager.getCache(RedisCacheConfig.CACHE_PRODUCT);
        if (cache != null) {
            Cache.ValueWrapper cached = cache.get(id);
            if (cached != null) {
                cacheHitCounter.increment();
                log.debug("Cache HIT for product {}", id);
                return (ProductDto) cached.get();
            }
        }

        cacheMissCounter.increment();
        log.debug("Cache MISS for product {} — acquiring distributed lock", id);

        // ── Acquire distributed lock ──────────────────────────────────────────
        // RLock is a Redis-backed lock: its state is stored in a Redis key.
        // All JVM instances that share the same Redis see the same lock state.
        // A plain Java synchronized block only coordinates within one JVM.
        //
        // Lock key is per-product-id: lock contention is isolated to a single
        // product. If we used a single global lock ("product-cache-lock"),
        // a cache miss on product #1 would block all threads loading product #2.
        RLock lock = redissonClient.getLock("lock:product:" + id);

        try {
            // tryLock(waitTime, leaseTime, unit):
            //   waitTime  = 500ms: if the lock is held, wait up to 500ms to acquire it.
            //               A thread that waits 500ms and still can't acquire throws
            //               InterruptedException — we treat this as a DB fallback (below).
            //   leaseTime = 3000ms: if the lock holder dies (JVM crash, OOM kill),
            //               Redis automatically releases the lock after 3 seconds.
            //               Without a leaseTime, a crashed lock holder leaves a
            //               permanent lock, blocking all subsequent requests forever.
            boolean acquired = lock.tryLock(500, 3000, TimeUnit.MILLISECONDS);

            if (acquired) {
                try {
                    // ── Second check (inside lock) ────────────────────────────
                    // This is the mandatory double-check. By the time we acquired
                    // the lock, the thread that held it before us may have already
                    // populated the cache. Without this check, we'd query the DB
                    // even though the answer is already in Redis — defeating the
                    // purpose of serializing the threads.
                    if (cache != null) {
                        Cache.ValueWrapper cachedAfterLock = cache.get(id);
                        if (cachedAfterLock != null) {
                            cacheHitCounter.increment();
                            log.debug("Cache HIT after lock acquisition for product {} " +
                                    "(another thread populated it)", id);
                            return (ProductDto) cachedAfterLock.get();
                        }
                    }

                    // ── Database query ────────────────────────────────────────
                    // We reach here only if:
                    //   1. We acquired the lock, AND
                    //   2. The cache is still empty (double-check confirmed miss).
                    // For N concurrent threads, only ONE thread executes this block.
                    log.debug("Loading product {} from database (lock holder)", id);
                    ProductDto dto = productRepository.findById(id)
                            .map(productMapper::toDto)
                            .orElseThrow(() -> new ProductNotFoundException(id));

                    // Populate the cache so all waiting threads find it warm.
                    if (cache != null) {
                        cache.put(id, dto);
                    }

                    return dto;

                } finally {
                    // CRITICAL: always release the lock in a finally block.
                    // If the DB query throws an exception and we don't release
                    // the lock, it stays held for the full leaseTime (3 seconds),
                    // blocking all other threads for those 3 seconds.
                    // The finally block ensures release even on exception.
                    lock.unlock();
                }
            } else {
                // We waited 500ms and couldn't acquire the lock.
                // This means the system is under extreme pressure.
                // Fall back to reading directly from the DB for this thread —
                // better to add one more DB query than to return an error
                // to the user. In practice, tryLock failure is extremely rare.
                log.warn("Could not acquire cache lock for product {} after 500ms — " +
                        "falling back to direct DB read", id);
                return productRepository.findById(id)
                        .map(productMapper::toDto)
                        .orElseThrow(() -> new ProductNotFoundException(id));
            }

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Lock acquisition interrupted for product {}", id, e);
            // Interrupted lock acquisition: fall back to direct DB read.
            return productRepository.findById(id)
                    .map(productMapper::toDto)
                    .orElseThrow(() -> new ProductNotFoundException(id));
        }
    }

    @Timed(value = "product.service.listByCategory", percentiles = {0.5, 0.95, 0.99})
    // SpEL key: concatenate category + page + size into a single cache key.
    // Without including page and size, all pages of the same category would
    // return the same (first) page. Page keys must encode their parameters.
    @Cacheable(cacheNames = RedisCacheConfig.CACHE_PRODUCT_PAGE,
            key = "#categoryId + ':' + #page + ':' + #size")
    public ProductPageResponse listProductsByCategory(Long categoryId, int page, int size) {
        Pageable pageable = PageRequest.of(page, size);
        Page<Product> productPage = productRepository.findActiveByCategoryId(categoryId, pageable);
        return toPageResponse(productPage);
    }

    @Timed(value = "product.service.flashSaleList", percentiles = {0.5, 0.95, 0.99})
    @Cacheable(cacheNames = RedisCacheConfig.CACHE_FLASH_SALE_LIST,
            key = "#page + ':' + #size")
    public ProductPageResponse listFlashSaleProducts(int page, int size) {
        Pageable pageable = PageRequest.of(page, size);
        Page<Product> productPage = productRepository.findActiveFlashSaleProducts(pageable);
        return toPageResponse(productPage);
    }

    @Timed(value = "product.service.search", percentiles = {0.5, 0.95, 0.99})
    @Cacheable(cacheNames = RedisCacheConfig.CACHE_SEARCH,
            key = "#query + ':' + #page + ':' + #size")
    public ProductPageResponse searchProducts(String query, int page, int size) {
        if (query == null || query.isBlank()) {
            return ProductPageResponse.empty();
        }
        // Sanitize: plainto_tsquery is safe against SQL injection by design,
        // but we strip leading/trailing whitespace and limit length to prevent
        // Redis key explosion from extremely long queries.
        String sanitizedQuery = query.strip();
        if (sanitizedQuery.length() > 200) {
            sanitizedQuery = sanitizedQuery.substring(0, 200);
        }
        Pageable pageable = PageRequest.of(page, size);
        Page<Product> results = productRepository.searchByFullText(sanitizedQuery, pageable);
        return toPageResponse(results);
    }

    public ProductDto getProductBySku(String sku) {
        return productRepository.findBySku(sku)
                .map(productMapper::toDto)
                .orElseThrow(() -> new ProductNotFoundException(sku));
    }

    // ─── WRITE OPERATIONS ─────────────────────────────────────────────────────

    @Transactional   // override class-level readOnly = true for writes
    @PreAuthorize("hasRole('ADMIN')")
    @Timed(value = "product.service.create", percentiles = {0.5, 0.95, 0.99})
    // Evict list/search caches on create — a new product must appear in listings
    // immediately after creation. Not evicting here means the new product is
    // invisible to browse/search until the TTL expires.
    @CacheEvict(cacheNames = {
            RedisCacheConfig.CACHE_PRODUCT_PAGE,
            RedisCacheConfig.CACHE_FLASH_SALE_LIST,
            RedisCacheConfig.CACHE_SEARCH
    }, allEntries = true)
    public ProductDto createProduct(CreateProductRequest request) {
        // Check for duplicate SKU before attempting the DB insert.
        // Without this check, a duplicate SKU throws a DataIntegrityViolationException
        // from the unique constraint, which is less informative than DuplicateSkuException
        // and harder to map to a clean 409 HTTP response.
        //
        // Race condition: two simultaneous creates with the same SKU both pass
        // this check and both attempt the insert. The DB unique constraint catches
        // the second one. This is fine — the constraint is the safety net,
        // the application check is the friendly error message.
        if (productRepository.existsBySku(request.sku())) {
            throw new DuplicateSkuException(request.sku());
        }

        Product product = productMapper.toEntity(request);
        Product saved = productRepository.save(product);

        productCreatedCounter.increment();
        log.info("Product created: id={}, sku={}", saved.getId(), saved.getSku());

        return productMapper.toDto(saved);
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    @Timed(value = "product.service.update", percentiles = {0.5, 0.95, 0.99})
    // @Caching allows combining multiple cache operations of the same type.
    // Evict both the individual product cache and all list/search caches.
    @Caching(evict = {
            @CacheEvict(cacheNames = RedisCacheConfig.CACHE_PRODUCT, key = "#id"),
            @CacheEvict(cacheNames = RedisCacheConfig.CACHE_PRODUCT_PAGE, allEntries = true),
            @CacheEvict(cacheNames = RedisCacheConfig.CACHE_FLASH_SALE_LIST, allEntries = true),
            @CacheEvict(cacheNames = RedisCacheConfig.CACHE_SEARCH, allEntries = true)
    })
    public ProductDto updateProduct(Long id, UpdateProductRequest request) {
        Product product = productRepository.findById(id)
                .orElseThrow(() -> new ProductNotFoundException(id));

        productMapper.updateEntityFromRequest(request, product);
        Product saved = productRepository.save(product);

        log.info("Product updated: id={}", saved.getId());
        return productMapper.toDto(saved);
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    @Caching(evict = {
            @CacheEvict(cacheNames = RedisCacheConfig.CACHE_PRODUCT, key = "#id"),
            @CacheEvict(cacheNames = RedisCacheConfig.CACHE_PRODUCT_PAGE, allEntries = true),
            @CacheEvict(cacheNames = RedisCacheConfig.CACHE_FLASH_SALE_LIST, allEntries = true),
            @CacheEvict(cacheNames = RedisCacheConfig.CACHE_SEARCH, allEntries = true)
    })
    public ProductDto activateFlashSale(Long id, java.math.BigDecimal salePrice) {
        Product product = productRepository.findById(id)
                .orElseThrow(() -> new ProductNotFoundException(id));

        if (salePrice.compareTo(product.getPrice()) >= 0) {
            throw new IllegalArgumentException(
                    "Flash sale price must be lower than the regular price");
        }

        product.setFlashSalePrice(salePrice);
        product.setFlashSaleActive(true);
        Product saved = productRepository.save(product);

        log.info("Flash sale activated for product {}: salePrice={}", id, salePrice);
        return productMapper.toDto(saved);
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    @Caching(evict = {
            @CacheEvict(cacheNames = RedisCacheConfig.CACHE_PRODUCT, key = "#id"),
            @CacheEvict(cacheNames = RedisCacheConfig.CACHE_PRODUCT_PAGE, allEntries = true),
            @CacheEvict(cacheNames = RedisCacheConfig.CACHE_FLASH_SALE_LIST, allEntries = true)
    })
    public void deactivateFlashSale(Long id) {
        Product product = productRepository.findById(id)
                .orElseThrow(() -> new ProductNotFoundException(id));

        product.setFlashSaleActive(false);
        product.setFlashSalePrice(null);
        productRepository.save(product);

        log.info("Flash sale deactivated for product {}", id);
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    @Caching(evict = {
            @CacheEvict(cacheNames = RedisCacheConfig.CACHE_PRODUCT, key = "#id"),
            @CacheEvict(cacheNames = RedisCacheConfig.CACHE_PRODUCT_PAGE, allEntries = true),
            @CacheEvict(cacheNames = RedisCacheConfig.CACHE_SEARCH, allEntries = true)
    })
    public void deleteProduct(Long id) {
        if (!productRepository.existsById(id)) {
            throw new ProductNotFoundException(id);
        }
        // Soft delete: set active = false instead of deleting the row.
        // Hard deletes break order history (an order references a product
        // by ID — if the product row is gone, the order detail page 404s).
        // Soft delete preserves referential integrity and allows recovery.
        productRepository.findById(id).ifPresent(product -> {
            product.setActive(false);
            productRepository.save(product);
        });
        log.info("Product soft-deleted: id={}", id);
    }

    // ─── HELPERS ──────────────────────────────────────────────────────────────

    private ProductPageResponse toPageResponse(Page<Product> page) {
        return new ProductPageResponse(
                page.getContent().stream().map(productMapper::toDto).toList(),
                page.getNumber(),
                page.getSize(),
                page.getTotalElements(),
                page.getTotalPages(),
                page.isLast()
        );
    }
}