package com.flashcore.order.aspect;

import com.flashcore.order.annotation.ShardedByUser;
import com.flashcore.order.shard.ShardContext;
import com.flashcore.order.shard.ShardKeyResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;

// @Order(1): this aspect must run BEFORE IdempotencyAspect (@Order(2)).
// If idempotency runs first, it tries to do a Redis lookup — which is fine.
// But if idempotency finds a cache miss and the method proceeds, the method
// needs the shard set. More critically: if @ShardedByUser ran AFTER the
// method started, the LazyConnectionDataSourceProxy would already have
// opened a connection on the wrong shard. Order guarantees the shard is set
// before any other aspect or the method itself runs.
@Slf4j
@Aspect
@Component
@Order(1)
@RequiredArgsConstructor
public class ShardKeyAspect {

    private final ShardKeyResolver shardKeyResolver;

    // Pointcut: intercept all methods annotated with @ShardedByUser
    // in any class within the order service package.
    @Around("@annotation(com.flashcore.order.annotation.ShardedByUser)")
    public Object setShardContext(ProceedingJoinPoint joinPoint) throws Throwable {
        ShardedByUser annotation = getAnnotation(joinPoint);
        Long userId = extractUserId(joinPoint, annotation.userIdParam());

        int shardIndex = shardKeyResolver.resolve(userId);
        ShardContext.set(shardIndex);

        log.debug("Shard context set: userId={}, shard={}", userId, shardIndex);

        try {
            return joinPoint.proceed();
        } finally {
            // MUST be in finally: if the method throws an exception, the shard
            // context must still be cleared to prevent the next request on this
            // thread from inheriting the wrong shard.
            ShardContext.clear();
            log.debug("Shard context cleared for userId={}", userId);
        }
    }

    private ShardedByUser getAnnotation(ProceedingJoinPoint joinPoint) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Method method = signature.getMethod();
        return method.getAnnotation(ShardedByUser.class);
    }

    private Long extractUserId(ProceedingJoinPoint joinPoint, String paramName) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Parameter[] parameters = signature.getMethod().getParameters();
        Object[] args = joinPoint.getArgs();

        for (int i = 0; i < parameters.length; i++) {
            if (parameters[i].getName().equals(paramName)) {
                Object value = args[i];
                if (value instanceof Long id) {
                    return id;
                }
                if (value instanceof Integer id) {
                    return id.longValue();
                }
                if (value instanceof String s) {
                    return Long.parseLong(s);
                }
                throw new IllegalArgumentException(
                        "Parameter '" + paramName + "' is not a numeric type: " +
                                (value != null ? value.getClass() : "null"));
            }
        }

        throw new IllegalArgumentException(
                "No parameter named '" + paramName + "' found on method: " +
                        signature.getMethod().getName());
    }
}