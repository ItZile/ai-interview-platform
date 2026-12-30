package com.example.guard;

import static com.example.guard.AiStage.ANSWER_EVALUATE;
import static com.example.guard.AiStage.RESUME_QUESTION_GEN;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.example.config.AiGuardProperties;
import com.example.handler.GlobalExceptionHandler;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

class AiCallGuardServiceTest {
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private final AiGuardProperties properties = new AiGuardProperties();
    private final AiGuardProperties.StagePolicy scoring = new AiGuardProperties.StagePolicy();
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final AiCallGuardService guard = new AiCallGuardService(properties, pool, metrics);

    AiCallGuardServiceTest() {
        scoring.setMaxConcurrentCalls(1);
        scoring.setRetryCount(1);
        scoring.setRetryWaitMillis(1L);
        properties.getStages().put(ANSWER_EVALUATE.name(), scoring);
    }

    @AfterEach
    void cleanup() {
        pool.shutdownNow();
        metrics.close();
    }

    private int status(AiGuardException failure) {
        return new GlobalExceptionHandler().handleAiGuardException(failure).getStatusCode().value();
    }

    @Test
    void retriesConnectionFailureOnceAndSeparatesMetrics() {
        AtomicInteger calls = new AtomicInteger();
        String result =
                guard.execute(
                        ANSWER_EVALUATE,
                        () -> {
                            if (calls.incrementAndGet() == 1) {
                                throw new ResourceAccessException(
                                        "connect", new ConnectException());
                            }
                            return "ok";
                        });
        assertEquals("ok", result);
        assertEquals(2, metrics.get("ai_call_attempts_total").counter().count());
        assertEquals(1, metrics.get("ai_call_total").tag("result", "success").counter().count());
    }

    @Test
    void retryBudgetIsStageSpecific() {
        for (var stage : new AiStage[] {ANSWER_EVALUATE, RESUME_QUESTION_GEN}) {
            AtomicInteger calls = new AtomicInteger();
            var failure =
                    assertThrows(
                            AiGuardException.class,
                            () ->
                                    guard.execute(
                                            stage,
                                            () -> {
                                                calls.incrementAndGet();
                                                throw new ConnectException("private details");
                                            }));
            assertEquals(502, status(failure));
            assertFalse(failure.getMessage().contains("private details"));
            assertEquals(stage == ANSWER_EVALUATE ? 2 : 1, calls.get());
        }
    }

    @Test
    void readTimeoutIsNotReplayed() {
        var failure =
                assertThrows(
                        AiGuardException.class,
                        () ->
                                guard.execute(
                                        ANSWER_EVALUATE,
                                        () -> {
                                            throw new ResourceAccessException(
                                                    "read", new SocketTimeoutException());
                                        }));
        assertEquals(504, status(failure));
        assertEquals(1, metrics.get("ai_call_attempts_total").counter().count());
    }

    @Test
    void timeoutInterruptsWorkerAndReleasesPermit() throws Exception {
        scoring.setTimeoutMillis(300L);
        CountDownLatch interrupted = new CountDownLatch(1);
        var failure =
                assertThrows(
                        AiGuardException.class,
                        () ->
                                guard.execute(
                                        ANSWER_EVALUATE,
                                        () -> {
                                            try {
                                                Thread.sleep(10000);
                                            } catch (InterruptedException e) {
                                                interrupted.countDown();
                                                throw e;
                                            }
                                            return "late";
                                        }));
        assertEquals(504, status(failure));
        assertTrue(interrupted.await(2, TimeUnit.SECONDS));
        assertEquals(1, metrics.get("ai_call_attempts_total").counter().count());
        assertEquals("ok", guard.execute(ANSWER_EVALUATE, () -> "ok"));
    }

    @Test
    void bulkheadRejectionsDoNotOpenCircuit() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<String> active =
                pool.submit(
                        () ->
                                guard.execute(
                                        ANSWER_EVALUATE,
                                        () -> {
                                            entered.countDown();
                                            release.await();
                                            return "first";
                                        }));
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            for (int i = 0; i < 12; i++) {
                var failure =
                        assertThrows(
                                AiGuardException.class,
                                () -> guard.execute(ANSWER_EVALUATE, () -> fail("舱壁拒绝仍调用模型")));
                assertEquals(AiErrorCode.AI_OVERLOADED, failure.getErrorCode());
                assertEquals(503, status(failure));
            }
        } finally {
            release.countDown();
        }
        assertEquals("first", active.get(3, TimeUnit.SECONDS));
        assertEquals("ok", guard.execute(ANSWER_EVALUATE, () -> "ok"));
    }

    @Test
    void executorRejectionReturns503WithoutOpeningCircuit() {
        pool.shutdown();
        for (int i = 0; i < 12; i++) {
            var failure =
                    assertThrows(
                            AiGuardException.class,
                            () -> guard.execute(ANSWER_EVALUATE, () -> "never"));
            assertEquals(AiErrorCode.AI_OVERLOADED, failure.getErrorCode());
            assertEquals(503, status(failure));
        }
        assertNull(metrics.find("ai_call_attempts_total").counter());
    }

    @Test
    void upstreamFailuresOpenOnlyTheAffectedCircuit() {
        for (int i = 0; i < 10; i++) {
            assertThrows(
                    AiGuardException.class,
                    () ->
                            guard.execute(
                                    ANSWER_EVALUATE,
                                    () -> {
                                        throw new IllegalStateException();
                                    }));
        }
        var failure =
                assertThrows(
                        AiGuardException.class,
                        () -> guard.execute(ANSWER_EVALUATE, () -> fail("熔断期间仍调用模型")));
        assertEquals(AiErrorCode.AI_CIRCUIT_OPEN, failure.getErrorCode());
        assertEquals(503, status(failure));
        assertEquals(10, metrics.get("ai_call_attempts_total").counter().count());
        assertEquals("ok", guard.execute(RESUME_QUESTION_GEN, () -> "ok"));
    }
}
