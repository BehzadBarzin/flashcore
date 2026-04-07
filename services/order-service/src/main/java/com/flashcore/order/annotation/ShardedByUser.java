package com.flashcore.order.annotation;

import java.lang.annotation.*;

// Methods annotated with @ShardedByUser tell the ShardKeyAspect
// to extract the userId from the annotated parameter and set ShardContext
// before the method executes. The aspect clears ShardContext in finally.
//
// Example usage:
//   public OrderDto createOrder(@ShardedByUser Long userId, CreateOrderRequest request)
//
// The userIdParam attribute specifies the parameter name that holds the userId
// when the method signature doesn't use @ShardedByUser on a parameter directly.
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface ShardedByUser {
    // Name of the method parameter containing the userId.
    // Default "userId" covers the common case.
    String userIdParam() default "userId";
}