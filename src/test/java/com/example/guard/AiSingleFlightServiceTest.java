package com.example.guard;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

class AiSingleFlightServiceTest {
    private static final String KEY = "TEST:failure";

    @Test
    void leaderExceptionReachesFollowersAndAllowsNewLeader() throws Exception {
        var failure = new AiGuardException(AiErrorCode.AI_UNAVAILABLE, "TEST", "unavailable");
        checkFailedFlight(
                () -> {
                    throw failure;
                },
                failure);
    }

    @Test
    void leaderErrorAlsoWakesFollowersAndAllowsNewLeader() throws Exception {
        var failure = new AssertionError("unexpected failure");
        checkFailedFlight(
                () -> {
                    throw failure;
                },
                failure);
    }

    private void checkFailedFlight(Callable<String> action, Throwable expected) throws Exception {
        var metrics = new SimpleMeterRegistry();
        var service = new AiSingleFlightService(metrics);
        var followers =
                metrics.counter("ai_singleflight_total", "stage", "TEST", "role", "follower");
        var pool = Executors.newFixedThreadPool(2);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try {
            var leader =
                    pool.submit(
                            () ->
                                    service.execute(
                                            KEY,
                                            () -> {
                                                started.countDown();
                                                assertTrue(release.await(10, TimeUnit.SECONDS));
                                                return action.call();
                                            }));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            var follower = pool.submit(() -> service.execute(KEY, () -> fail("重复执行")));
            await().atMost(5, TimeUnit.SECONDS).until(() -> followers.count() == 1);
            release.countDown();

            for (var task : List.of(leader, follower)) {
                var error =
                        assertThrows(ExecutionException.class, () -> task.get(3, TimeUnit.SECONDS));
                assertSame(expected, error.getCause());
            }
            assertEquals("recovered", service.execute(KEY, () -> "recovered", Duration.ZERO));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void timeoutAndInterruptionDoNotCancelOrEvictTheLeader() throws Exception {
        var metrics = new SimpleMeterRegistry();
        var service = new AiSingleFlightService(metrics);
        var followers =
                metrics.counter("ai_singleflight_total", "stage", "TEST", "role", "follower");
        var pool = Executors.newFixedThreadPool(2);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        Callable<String> unexpected = () -> fail("等待者提前删除了共享任务");
        try {
            var leader =
                    pool.submit(
                            () ->
                                    service.execute(
                                            KEY,
                                            () -> {
                                                started.countDown();
                                                assertTrue(release.await(10, TimeUnit.SECONDS));
                                                return "original";
                                            }));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            var timeout =
                    assertThrows(
                            AiGuardException.class,
                            () -> service.execute(KEY, unexpected, Duration.ZERO));
            assertEquals(AiErrorCode.AI_TIMEOUT, timeout.getErrorCode());

            Thread.currentThread().interrupt();
            try {
                var interrupted =
                        assertThrows(
                                AiGuardException.class, () -> service.execute(KEY, unexpected));
                assertEquals(AiErrorCode.AI_UNAVAILABLE, interrupted.getErrorCode());
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
            // 新到的等待者仍然能加入原任务，不能再次调用模型。
            var waiting = pool.submit(() -> service.execute(KEY, unexpected));
            await().atMost(5, TimeUnit.SECONDS).until(() -> followers.count() == 3);
            release.countDown();
            assertEquals("original", leader.get(3, TimeUnit.SECONDS));
            assertEquals("original", waiting.get(3, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("10 个并发相同 key 的请求，只触发 1 次真实调用")
    void concurrentSameKeyCallSupplierOnlyOnce() throws Exception {
        var metrics = new SimpleMeterRegistry();
        AiSingleFlightService service = new AiSingleFlightService(metrics);
        AtomicInteger modelCalls = new AtomicInteger();

        int threads = 10;
        CountDownLatch ready = new CountDownLatch(threads); // 所有线程就位
        CountDownLatch go = new CountDownLatch(1); // 统一放行，制造真实并发
        CountDownLatch finish = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);

        List<Future<String>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(
                        pool.submit(
                                () -> {
                                    ready.countDown();
                                    go.await();
                                    return service.execute(
                                            "TEST:evaluate",
                                            () -> {
                                                modelCalls.incrementAndGet();
                                                assertTrue(finish.await(10, TimeUnit.SECONDS));
                                                return "AI_RESULT";
                                            });
                                }));
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS), "线程池未能在 5 秒内就绪");
            go.countDown();

            // 直到其他线程都加入同一次计算，才让模型返回。避免依赖机器的调度速度。
            var followers =
                    metrics.counter("ai_singleflight_total", "stage", "TEST", "role", "follower");
            await().atMost(5, TimeUnit.SECONDS).until(() -> followers.count() == threads - 1);
            finish.countDown();
            for (Future<String> f : futures) {
                assertEquals("AI_RESULT", f.get(5, TimeUnit.SECONDS), "follower 必须拿到 leader 的结果");
            }
        } finally {
            go.countDown();
            finish.countDown();
            pool.shutdownNow();
        }

        assertEquals(
                1, metrics.get("ai_singleflight_total").tag("role", "leader").counter().count());
        assertEquals(
                9, metrics.get("ai_singleflight_total").tag("role", "follower").counter().count());
        assertEquals(1, modelCalls.get(), "10 个并发相同 key 只应触发 1 次真实模型调用");
    }

    @Test
    @DisplayName("不同 key 互不干扰，各自真实执行")
    void differentKeysNotShareResult() {
        AiSingleFlightService service = new AiSingleFlightService(new SimpleMeterRegistry());
        AtomicInteger modelCalls = new AtomicInteger();

        Callable<String> supplier =
                () -> {
                    modelCalls.incrementAndGet();
                    return "AI_RESULT";
                };

        assertEquals("AI_RESULT", service.execute("TEST:key-a", supplier));
        assertEquals("AI_RESULT", service.execute("TEST:key-b", supplier));

        assertEquals(2, modelCalls.get(), "key 不同必须各自调用，不能错误复用");
    }

    @Test
    @DisplayName("单飞不缓存结果：串行重复调用会再次执行（这是它与结果缓存的核心区别）")
    void singleFlightNotCacheResult() {
        AiSingleFlightService service = new AiSingleFlightService(new SimpleMeterRegistry());
        AtomicInteger modelCalls = new AtomicInteger();

        Callable<String> supplier =
                () -> {
                    modelCalls.incrementAndGet();
                    return "AI_RESULT";
                };

        // 串行调用：第 1 次是 leader；第 2 次因 entry 已在 finally 中被清理，仍然是 leader
        assertEquals("AI_RESULT", service.execute("TEST:cached", supplier));
        assertEquals("AI_RESULT", service.execute("TEST:cached", supplier));

        assertEquals(
                2,
                modelCalls.get(),
                "单飞只合并 in-flight 请求，不缓存结果；时间窗口内的重复由 AiDistributedDedupService 兜底");
    }

    @Test
    @DisplayName("leader 失败时异常原样抛出，而不是静默返回 null")
    void leaderFailurePropagateException() {
        AiSingleFlightService service = new AiSingleFlightService(new SimpleMeterRegistry());

        Callable<String> boom =
                () -> {
                    throw new IllegalStateException("模型挂了");
                };

        IllegalStateException ex =
                assertThrows(IllegalStateException.class, () -> service.execute("TEST:boom", boom));
        assertEquals("模型挂了", ex.getMessage());
    }
}
