package com.flashcore.inventory.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.aop.interceptor.AsyncUncaughtExceptionHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

@Slf4j
@Configuration
@EnableAsync
public class AsyncConfig implements AsyncConfigurer {

    // The inventory service uses @Async only for cache eviction notifications —
    // a lightweight background task, so a small pool is appropriate.
    // For heavier async work (see order-service, Chapter 7), pools are larger
    // and isolated by concern to prevent one task type from starving another.
    @Bean(name = "cacheEvictionExecutor")
    public Executor cacheEvictionExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(5);
        executor.setQueueCapacity(50);
        executor.setThreadNamePrefix("cache-evict-");
        // CallerRunsPolicy: if the queue is full, the calling thread executes
        // the task itself rather than rejecting it. For cache evictions this
        // is acceptable — a slightly slower write is better than a dropped eviction
        // that leaves stale data in Redis indefinitely.
        executor.setRejectedExecutionHandler(
                new java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy()
        );
        executor.initialize();
        return executor;
    }

    @Override
    public AsyncUncaughtExceptionHandler getAsyncUncaughtExceptionHandler() {
        // Exceptions thrown from @Async methods are lost by default (the thread
        // just dies silently). This handler logs them so they appear in Loki
        // and increment the error counter in Micrometer.
        return (throwable, method, params) ->
                log.error("Uncaught exception in async method {}: {}",
                        method.getName(), throwable.getMessage(), throwable);
    }
}