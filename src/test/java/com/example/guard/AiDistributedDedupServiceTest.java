package com.example.guard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.Test;
import org.redisson.api.RBucket;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

class AiDistributedDedupServiceTest {
    private static final String KEY = "ANSWER_EVALUATE:example";
    private final List<String> events = new ArrayList<>();
    private boolean available = true;
    private boolean interrupted;
    private boolean stillOwner = true;
    private RuntimeException writeFailure;
    private RuntimeException unlockFailure;
    private String cached;
    private String publishedWhileWaiting;

    // 只实现去重所需的接口操作，在拿锁时模拟其他实例刚刚完成写入。
    private final RBucket<?> bucket =
            stub(
                    RBucket.class,
                    (method, args) ->
                            switch (method) {
                                case "get" -> cached;
                                case "set" -> {
                                    if (writeFailure != null) throw writeFailure;
                                    assertEquals(Duration.ofMinutes(5), args[1]);
                                    cached = (String) args[0];
                                    yield null;
                                }
                                default -> fail(method);
                            });
    private final RLock lock =
            stub(
                    RLock.class,
                    (method, args) ->
                            switch (method) {
                                case "tryLock" -> {
                                    if (interrupted) throw new InterruptedException();
                                    cached = publishedWhileWaiting;
                                    yield available;
                                }
                                case "isHeldByCurrentThread" -> stillOwner;
                                case "unlock" -> {
                                    if (unlockFailure != null) throw unlockFailure;
                                    yield null;
                                }
                                default -> fail(method);
                            });
    private final RedissonClient client =
            stub(
                    RedissonClient.class,
                    (method, args) ->
                            switch (method) {
                                case "getBucket" -> bucket;
                                case "getLock" -> lock;
                                default -> fail(method);
                            });
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final AiDistributedDedupService service =
            new AiDistributedDedupService(client, metrics);

    private double lockAttempts() {
        return metrics.counter("ai_lock_attempts_total", "stage", "ANSWER_EVALUATE").count();
    }

    @FunctionalInterface
    private interface Operation {
        Object apply(String method, Object[] args) throws InterruptedException;
    }

    private <T> T stub(Class<T> type, Operation handler) {
        return type.cast(
                Proxy.newProxyInstance(
                        type.getClassLoader(),
                        new Class<?>[] {type},
                        (proxy, method, args) -> {
                            events.add(method.getName());
                            return handler.apply(method.getName(), args);
                        }));
    }

    @Test
    void interruptBeforeAcquisitionPreservesFlagAndNeverUnlocks() {
        interrupted = true;
        try {
            var failure =
                    assertThrows(
                            AiGuardException.class,
                            () -> service.execute(KEY, () -> fail("未持锁就调用了模型")));
            assertEquals(AiErrorCode.AI_UNAVAILABLE, failure.getErrorCode());
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(1, lockAttempts());
            assertFalse(events.contains("unlock"));
            assertFalse(events.contains("set"));
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void cacheWriteFailureStillReleasesTheLockExactlyOnce() {
        writeFailure = new IllegalStateException("cache unavailable");
        var failure =
                assertThrows(
                        IllegalStateException.class, () -> service.execute(KEY, () -> "complete"));
        assertSame(writeFailure, failure);
        assertNull(cached);
        assertEquals(1, Collections.frequency(events, "unlock"));
        assertTrue(events.indexOf("set") < events.indexOf("unlock"));
    }

    @Test
    void lostOwnershipMustNotReleaseSomeoneElsesLock() {
        var failure = new IllegalStateException("model failed");
        assertSame(
                failure,
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                service.execute(
                                        KEY,
                                        () -> {
                                            stillOwner = false;
                                            throw failure;
                                        })));
        assertFalse(events.contains("unlock"));
        assertFalse(events.contains("set"));
    }

    @Test
    void unlockFailureDoesNotReplaceTheModelFailure() {
        var failure = new AiGuardException(AiErrorCode.AI_TIMEOUT, "ANSWER_EVALUATE", "timeout");
        unlockFailure = new IllegalStateException("unlock failed");
        var thrown =
                assertThrows(
                        AiGuardException.class,
                        () ->
                                service.execute(
                                        KEY,
                                        () -> {
                                            throw failure;
                                        }));
        assertSame(failure, thrown);
        assertEquals(List.of(unlockFailure), List.of(thrown.getSuppressed()));
        assertFalse(events.contains("set"));
    }

    @Test
    void cacheHitSkipsLock() {
        cached = "cached";
        assertEquals("cached", service.execute(KEY, () -> fail("重复调用")));
        assertFalse(events.contains("getLock"));
        assertEquals(0, lockAttempts());
    }

    @Test
    void rechecksAfterAcquiringLock() {
        publishedWhileWaiting = "other instance";
        assertEquals("other instance", service.execute(KEY, () -> fail("重复调用")));
        assertEquals(1, lockAttempts());
        assertTrue(events.contains("unlock"));
    }

    @Test
    void publishesSuccessBeforeUnlock() {
        assertEquals("answer", service.execute(KEY, () -> "answer"));
        assertEquals("answer", cached);
        assertEquals(1, lockAttempts());
        assertTrue(events.indexOf("unlock") > events.indexOf("set"));
    }

    @Test
    void lockTimeoutNeverBypassesLock() {
        available = false;
        var error =
                assertThrows(
                        AiGuardException.class, () -> service.execute(KEY, () -> fail("绕过锁调用")));
        assertEquals(AiErrorCode.AI_TIMEOUT, error.getErrorCode());
        assertEquals(1, metrics.counter("ai_lock_waits_total", "stage", "ANSWER_EVALUATE").count());
        assertEquals(2, Collections.frequency(events, "tryLock"));
        assertEquals(1, lockAttempts());
        assertFalse(events.contains("unlock"));
    }

    @Test
    void preservesGuardFailureAndReleasesLock() {
        var failure = new AiGuardException(AiErrorCode.AI_OVERLOADED, "ANSWER_EVALUATE", "busy");
        var thrown =
                assertThrows(
                        AiGuardException.class,
                        () ->
                                new AiSingleFlightService(new SimpleMeterRegistry())
                                        .execute(
                                                KEY,
                                                () ->
                                                        service.execute(
                                                                KEY,
                                                                () -> {
                                                                    throw failure;
                                                                })));
        assertSame(failure, thrown);
        assertTrue(events.contains("unlock"));
        assertFalse(events.contains("set"));
    }
}
