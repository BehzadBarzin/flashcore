package com.flashcore.order.shard;

import org.springframework.stereotype.Component;

@Component
public class ShardKeyResolver {

    // Number of shards is a deployment constant.
    // Changing this value after data exists requires a full data migration
    // (all existing orders must be rehashed and possibly moved to new shards).
    // This is the most painful aspect of modulo sharding.
    private static final int NUM_SHARDS = 3;

    // Resolves the shard index for a given userId.
    // userId 1 → shard 1, userId 2 → shard 2, userId 3 → shard 0.
    //
    // Math.abs() guard: Long.MIN_VALUE.abs() == Long.MIN_VALUE (overflow),
    // so we use Math.floorMod() which always returns a non-negative result
    // regardless of the sign of userId.
    public int resolve(Long userId) {
        if (userId == null) {
            throw new IllegalArgumentException(
                    "userId must not be null for shard key resolution");
        }
        return (int) Math.floorMod(userId, NUM_SHARDS);
    }

    public int getNumShards() {
        return NUM_SHARDS;
    }
}