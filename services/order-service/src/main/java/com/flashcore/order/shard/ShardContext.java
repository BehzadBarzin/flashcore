package com.flashcore.order.shard;

// ShardContext is the communication channel between the AOP aspect
// (which sets the shard key) and AbstractRoutingDataSource (which reads it).
//
// ThreadLocal<Integer> is the right tool because:
//   1. It is per-thread: each HTTP request's thread has its own value.
//   2. It requires no synchronization: no shared mutable state.
//   3. It is zero-overhead for reads (just a thread-local array lookup).
//
// What breaks without clearing: Tomcat reuses threads from a pool.
// If ShardContext.set(2) is called on a request and the value is never
// cleared, the next request on that thread inherits shard=2 regardless
// of its own userId. This causes silent cross-shard data corruption.
// The ShardKeyAspect clears the context in its finally block.
public final class ShardContext {

    private static final ThreadLocal<Integer> CURRENT_SHARD =
            new ThreadLocal<>();

    private ShardContext() {}

    public static void set(int shardIndex) {
        CURRENT_SHARD.set(shardIndex);
    }

    public static Integer get() {
        return CURRENT_SHARD.get();
    }

    public static void clear() {
        // Removes the value from the ThreadLocal map entry for this thread.
        // Without this call, the JVM keeps a reference to the Integer object
        // in the thread's ThreadLocalMap forever (until the thread dies),
        // which is a memory leak in long-lived thread pools.
        CURRENT_SHARD.remove();
    }
}