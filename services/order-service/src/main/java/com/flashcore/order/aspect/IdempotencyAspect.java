package com.flashcore.order.aspect;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashcore.order.annotation.Idempotent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.concurrent.TimeUnit;

// @Order(2): runs after ShardKeyAspect (@Order(1)) so the shard is already
// set by the time the method body (or cached result lookup) executes.
@Slf4j
@Aspect
@Component
@Order(2)
@RequiredArgsConstructor
public class IdempotencyAspect {

    private final RedissonClient redissonClient;
    private final ObjectMapper objectMapper;

    private static final String KEY_PREFIX = "idempotency:";

    @Around("@annotation(idempotent)")
    public Object checkIdempotency(ProceedingJoinPoint joinPoint,
                                   Idempotent idempotent) throws Throwable {

        // Extract the idempotency key from the current HTTP request header.
        // RequestContextHolder is ThreadLocal-backed — it holds the current
        // servlet request for the processing thread. This is how we access
        // request headers inside an AOP aspect without passing them as parameters.
        String idempotencyKey = extractIdempotencyKey(idempotent.keyHeader());

        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            // If the client didn't send an idempotency key, proceed normally
            // (idempotency is not enforced for requests without a key).
            // In strict mode you'd return HTTP 400 here — your choice.
            log.debug("No idempotency key provided — proceeding without idempotency check");
            return joinPoint.proceed();
        }

        String redisKey = KEY_PREFIX + idempotencyKey;
        RBucket<String> bucket = redissonClient.getBucket(redisKey);

        // Check cache first (fast path for duplicate requests)
        String cachedJson = bucket.get();
        if (cachedJson != null) {
            log.info("Idempotency cache HIT for key={} — returning cached result", idempotencyKey);
            // Deserialize the cached response to the method's return type.
            // We stored the JSON serialization of the actual return value.
            Class<?> returnType = ((org.aspectj.lang.reflect.MethodSignature)
                    joinPoint.getSignature()).getReturnType();
            return objectMapper.readValue(cachedJson, returnType);
        }

        // Cache miss: execute the method
        log.debug("Idempotency cache MISS for key={} — executing method", idempotencyKey);
        Object result = joinPoint.proceed();

        // Store the result in Redis with the configured TTL.
        // This must happen AFTER the method completes successfully.
        // If the method throws, we do NOT cache (throw is propagated from joinPoint.proceed()).
        // Caching a failure result would permanently block the client from retrying a
        // recoverable error (e.g. a transient DB failure).
        if (result != null) {
            String json = objectMapper.writeValueAsString(result);
            bucket.set(json, idempotent.ttlHours(), TimeUnit.HOURS);
            log.debug("Cached idempotency result for key={}, ttl={}h",
                    idempotencyKey, idempotent.ttlHours());
        }

        return result;
    }

    private String extractIdempotencyKey(String headerName) {
        try {
            ServletRequestAttributes attrs =
                    (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            if (attrs == null) return null;
            return attrs.getRequest().getHeader(headerName);
        } catch (Exception e) {
            log.warn("Could not extract idempotency key from request: {}", e.getMessage());
            return null;
        }
    }
}