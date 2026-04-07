package com.flashcore.notification.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

// Stores a record of each email sent, keyed by (eventType, orderId).
// Before sending any email, the consumer checks this service.
// If a record exists, the send is skipped — the email was already delivered.
//
// This is the consumer-side idempotency guard that complements the
// at-least-once Kafka guarantee. Without it, every Kafka rebalance
// that replays an already-processed message sends a duplicate email.
@Slf4j
@Service
@RequiredArgsConstructor
public class EmailDeduplicationService {

    private final RedissonClient redissonClient;

    @Value("${app.notification.deduplication-ttl-hours:72}")
    private long deduplicationTtlHours;

    private static final String KEY_PREFIX = "notification:sent:";

    // Returns true if this email has already been sent.
    public boolean alreadySent(String eventType, Long orderId) {
        String key = KEY_PREFIX + eventType + ":" + orderId;
        RBucket<String> bucket = redissonClient.getBucket(key);
        return bucket.get() != null;
    }

    // Records that this email has been sent.
    // Called AFTER a successful email send — never before.
    // If recording fails (Redis unavailable), we accept the risk of a duplicate
    // email rather than failing the Kafka commit (which would cause an infinite retry loop).
    public void markAsSent(String eventType, Long orderId) {
        String key = KEY_PREFIX + eventType + ":" + orderId;
        RBucket<String> bucket = redissonClient.getBucket(key);
        // Store "1" as the value — we only care about key existence, not value.
        bucket.set("1", deduplicationTtlHours, TimeUnit.HOURS);
        log.debug("Marked notification as sent: eventType={}, orderId={}", eventType, orderId);
    }
}