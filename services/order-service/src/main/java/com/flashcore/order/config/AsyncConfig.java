package com.flashcore.order.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.aop.interceptor.AsyncUncaughtExceptionHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.util.concurrent.Executor;

// Two named thread pools are defined here because order processing and
// Kafka event publishing have different characteristics:
//
// orderProcessingExecutor: CPU-bound + DB I/O. Each task is relatively
//   short (milliseconds). Small core pool is fine. Allows backpressure
//   (bounded queue) so that if orders queue up faster than they process,
//   the system slows rather than running out of memory.
//
// kafkaPublishExecutor: network I/O to Kafka brokers. Latency can spike
//   during broker elections or rebalances. Tasks can wait 100ms+. A larger
//   core pool prevents order processing threads from being blocked waiting
//   for Kafka acks.
//
// Why isolation matters: without separate pools, a Kafka broker slowdown
// would cause Kafka-publishing tasks to occupy all threads in the shared pool,
// starving order processing tasks from executing — the service becomes unresponsive
// even though the DB is healthy. Thread pool isolation is a bulkhead pattern
// at the JVM level.
@Slf4j
@Configuration
@EnableAsync
@EnableScheduling
public class AsyncConfig implements AsyncConfigurer {

    @Bean(name = "orderProcessingExecutor")
    public Executor orderProcessingExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(10);
        executor.setMaxPoolSize(20);
        // A bounded queue provides backpressure: if all 20 threads are busy
        // and the queue reaches 500, CallerRunsPolicy executes the task on
        // the submitting thread (HTTP request thread), slowing ingestion
        // naturally instead of throwing RejectedExecutionException.
        executor.setQueueCapacity(500);
        executor.setThreadNamePrefix("order-proc-");
        executor.setRejectedExecutionHandler(
                new java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy());
        executor.initialize();
        return executor;
    }

    @Bean(name = "kafkaPublishExecutor")
    public Executor kafkaPublishExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(5);
        executor.setMaxPoolSize(15);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("kafka-pub-");
        executor.setRejectedExecutionHandler(
                new java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy());
        executor.initialize();
        return executor;
    }

    // ThreadPoolTaskScheduler for @Scheduled jobs.
    // A dedicated scheduler thread pool prevents scheduled jobs from
    // blocking the async executors above. A cron job that takes 10 seconds
    // should not prevent Kafka publishes from running.
    @Bean
    public ThreadPoolTaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(3);
        scheduler.setThreadNamePrefix("scheduler-");
        // Log uncaught exceptions from scheduled tasks instead of silently swallowing them.
        scheduler.setErrorHandler(t ->
                log.error("Uncaught exception in scheduled task: {}", t.getMessage(), t));
        return scheduler;
    }

    @Override
    public AsyncUncaughtExceptionHandler getAsyncUncaughtExceptionHandler() {
        return (throwable, method, params) ->
                log.error("Uncaught async exception in {}: {}",
                        method.getName(), throwable.getMessage(), throwable);
    }
}