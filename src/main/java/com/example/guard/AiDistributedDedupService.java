package com.example.guard;

import io.micrometer.core.instrument.MeterRegistry;

import org.redisson.api.RBucket;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

@Service
public class AiDistributedDedupService {
    private final RedissonClient redissonClient;

    private final MeterRegistry metrics;

    public AiDistributedDedupService(RedissonClient redissonClient, MeterRegistry metrics) {
        this.metrics = metrics;
        this.redissonClient = redissonClient;
    }

    public String execute(String key, Supplier<String> supplier) {
        String stage = key.split(":", 2)[0];
        RBucket<String> bucket = redissonClient.getBucket("result:" + key);
        String cached = bucket.get();
        if (cached != null) {
            metrics.counter("ai_cache_total", "stage", stage, "result", "hit").increment();
            return cached;
        }

        RLock lock = redissonClient.getLock("lock:" + key);
        // 首查未命中后才尝试加锁，包含立即拿到锁的请求。
        metrics.counter("ai_lock_attempts_total", "stage", stage).increment();
        try {
            // 不指定租期，由 Redisson 看门狗续期。等待超时禁止绕过锁调用模型。
            if (!lock.tryLock(0, TimeUnit.SECONDS)) {
                metrics.counter("ai_lock_waits_total", "stage", stage).increment();
                if (!lock.tryLock(45, TimeUnit.SECONDS)) {
                    metrics.counter("ai_cache_total", "stage", stage, "result", "lock_timeout")
                            .increment();
                    throw new AiGuardException(AiErrorCode.AI_TIMEOUT, stage, "等待其他实例生成结果超时");
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AiGuardException(AiErrorCode.AI_UNAVAILABLE, stage, "等待分布式锁被中断");
        }

        // 业务与解锁同时失败时，try-with-resources 将解锁异常附在原始异常上。
        try (HeldLock ignored = new HeldLock(lock)) {
            // 首次读取和获得锁之间，其他实例可能已经写入结果。
            cached = bucket.get();
            if (cached != null) {
                metrics.counter("ai_cache_total", "stage", stage, "result", "lock_hit").increment();
                return cached;
            }
            metrics.counter("ai_cache_total", "stage", stage, "result", "miss").increment();
            String result = supplier.get();
            bucket.set(result, Duration.ofMinutes(5));
            return result;
        }
    }

    private record HeldLock(RLock lock) implements AutoCloseable {
        @Override
        public void close() {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }
}
