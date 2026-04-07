package com.flashcore.order.annotation;

import java.lang.annotation.*;

// Methods annotated with @Idempotent are intercepted by IdempotencyAspect.
// The aspect reads the Idempotency-Key HTTP header, checks Redis,
// and either returns a cached response (duplicate) or executes the
// method and caches the result (first-time).
//
// keyHeader: the HTTP header containing the idempotency key.
// ttlHours:  how long to cache the response in Redis.
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface Idempotent {
    String keyHeader() default "Idempotency-Key";
    int ttlHours() default 24;
}