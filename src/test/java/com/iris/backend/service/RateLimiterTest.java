package com.iris.backend.service;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RateLimiterTest {

    private long now = 1_000_000;
    private final RateLimiter limiter = new RateLimiter() {
        @Override
        long now() {
            return now;
        }
    };

    @Test
    void allowsUpToTheLimit() {
        for (int i = 0; i < 3; i++) assertThat(limiter.tryAcquire("a", 3)).isTrue();
        assertThat(limiter.tryAcquire("a", 3)).isFalse();
        assertThat(limiter.tryAcquire("b", 3)).isTrue();
    }

    @Test
    void checkThrows429() {
        limiter.check("a", 1);
        assertThatThrownBy(() -> limiter.check("a", 1)).hasMessageContaining("429");
    }

    @Test
    void startsAgainAfterAMinute() {
        limiter.check("a", 1);
        now += 59_999;
        assertThat(limiter.tryAcquire("a", 1)).isFalse();
        now += 1;
        assertThatCode(() -> limiter.check("a", 1)).doesNotThrowAnyException();
    }

    @Test
    void countsCorrectlyInParallel() {
        assertThat(IntStream.range(0, 1000).parallel().filter(i -> limiter.tryAcquire("a", 100)).count()).isEqualTo(100);
    }

    @Test
    void oldEntriesAreRemovedButActiveOnesKept() {
        for (int i = 0; i < 10_001; i++) limiter.tryAcquire("alt" + i, 1);
        now += 30_000;
        limiter.tryAcquire("neu", 1);
        now += 30_000;
        limiter.tryAcquire("noch einer", 1);
        assertThat((Map<?, ?>) ReflectionTestUtils.getField(limiter, RateLimiter.class, "windows")).hasSize(2);
        assertThat(limiter.tryAcquire("neu", 1)).isFalse();
    }

    @Test
    void usesTheRealClock() {
        assertThat(new RateLimiter().now()).isCloseTo(System.currentTimeMillis(), org.assertj.core.data.Offset.offset(5000L));
    }
}
