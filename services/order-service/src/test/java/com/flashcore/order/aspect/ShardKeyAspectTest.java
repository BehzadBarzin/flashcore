package com.flashcore.order.aspect;

import com.flashcore.order.annotation.ShardedByUser;
import com.flashcore.order.shard.ShardContext;
import com.flashcore.order.shard.ShardKeyResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ShardKeyAspectTest {

    private ShardKeyAspect aspect;
    private TestShardedService proxiedService;

    @BeforeEach
    void setUp() {
        ShardKeyResolver resolver = new ShardKeyResolver();
        aspect = new ShardKeyAspect(resolver);

        // Manually create an AspectJ proxy around the test service.
        // This simulates exactly what Spring does at runtime —
        // the aspect is woven around the bean via a JDK dynamic proxy.
        AspectJProxyFactory factory = new AspectJProxyFactory(new TestShardedService());
        factory.addAspect(aspect);
        proxiedService = factory.getProxy();
    }

    @AfterEach
    void tearDown() {
        ShardContext.clear();
    }

    @Test
    @DisplayName("userId=3 → shard 0 (3 % 3 = 0)")
    void shardContext_setCorrectly_userId3() {
        Integer capturedShard = proxiedService.getShardForUser(3L);
        // ShardContext is cleared after the method returns, so we capture it inside
        assertThat(capturedShard).isEqualTo(0);
    }

    @Test
    @DisplayName("userId=1 → shard 1 (1 % 3 = 1)")
    void shardContext_setCorrectly_userId1() {
        Integer capturedShard = proxiedService.getShardForUser(1L);
        assertThat(capturedShard).isEqualTo(1);
    }

    @Test
    @DisplayName("userId=2 → shard 2 (2 % 3 = 2)")
    void shardContext_setCorrectly_userId2() {
        Integer capturedShard = proxiedService.getShardForUser(2L);
        assertThat(capturedShard).isEqualTo(2);
    }

    @Test
    @DisplayName("ShardContext is cleared after method completes normally")
    void shardContext_clearedAfterMethodCompletes() {
        proxiedService.getShardForUser(1L);
        assertThat(ShardContext.get())
                .as("ShardContext must be null after method returns")
                .isNull();
    }

    @Test
    @DisplayName("ShardContext is cleared even when method throws")
    void shardContext_clearedAfterMethodThrows() {
        assertThatThrownBy(() -> proxiedService.throwingMethod(1L))
                .isInstanceOf(RuntimeException.class);

        assertThat(ShardContext.get())
                .as("ShardContext must be null even after exception")
                .isNull();
    }

    @Test
    @DisplayName("Large userId — Math.floorMod prevents negative shard")
    void shardContext_largeUserId_noNegativeShard() {
        // Long.MAX_VALUE = 9223372036854775807 → floorMod(_, 3) = 1
        Integer capturedShard = proxiedService.getShardForUser(Long.MAX_VALUE);
        assertThat(capturedShard).isGreaterThanOrEqualTo(0);
        assertThat(capturedShard).isLessThan(3);
    }

    // ── Test service: a plain class with @ShardedByUser annotations ──────────

    static class TestShardedService {

        @ShardedByUser(userIdParam = "userId")
        public Integer getShardForUser(Long userId) {
            // Capture the shard that the aspect set
            return ShardContext.get();
        }

        @ShardedByUser(userIdParam = "userId")
        public void throwingMethod(Long userId) {
            throw new RuntimeException("intentional test exception");
        }
    }
}