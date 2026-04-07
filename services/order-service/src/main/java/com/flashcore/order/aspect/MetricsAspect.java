package com.flashcore.order.aspect;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;
import org.springframework.stereotype.Component;

// MetricsAspect instruments every public method in the service layer
// with a Micrometer Timer. This provides p50/p95/p99 latency histograms
// for every business operation without adding @Timed to each method.
//
// Why AOP instead of @Timed?
// @Timed must be applied to each method individually. MetricsAspect covers
// every service method with a single pointcut. When a new method is added,
// it is instrumented automatically with no code change.
// The trade-off: AOP-based metrics are slightly harder to test and require
// the Spring proxy to be active (doesn't work when calling a method on 'this').
@Slf4j
@Aspect
@Component
@RequiredArgsConstructor
public class MetricsAspect {

    private final MeterRegistry meterRegistry;

    // Pointcut: all public methods in any class in the order service package.
    // Adjust the package path if you want to limit to specific layers.
    @Pointcut("execution(public * com.flashcore.order.service.*.*(..))")
    public void serviceLayer() {}

    @Around("serviceLayer()")
    public Object timeServiceMethod(ProceedingJoinPoint joinPoint) throws Throwable {
        String className  = joinPoint.getTarget().getClass().getSimpleName();
        String methodName = joinPoint.getSignature().getName();

        // Timer.Sample records the start time. We don't start the timer
        // until here (not at @Before) because we want to measure only
        // the method execution time, not AOP overhead.
        Timer.Sample sample = Timer.start(meterRegistry);

        boolean success = true;
        try {
            return joinPoint.proceed();
        } catch (Throwable t) {
            success = false;
            throw t;
        } finally {
            // Tag with outcome (success/failure) to split the histogram.
            // Without this tag, you can't tell in Grafana whether p99 latency
            // is driven by successful or failed requests.
            sample.stop(Timer.builder("order.service.method.duration")
                    .tag("class",   className)
                    .tag("method",  methodName)
                    .tag("outcome", success ? "success" : "failure")
                    .description("Duration of order service method execution")
                    .publishPercentiles(0.5, 0.95, 0.99)
                    .register(meterRegistry));
        }
    }
}