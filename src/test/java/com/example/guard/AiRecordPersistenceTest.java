package com.example.guard;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.config.ThreadPoolConfig;
import com.example.mapper.InterviewRecordMapper;
import com.example.pojo.InterviewRecord;
import com.example.service.InterviewService;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.ToIntFunction;

class AiRecordPersistenceTest {
    private final List<String> events = new ArrayList<>();
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private ToIntFunction<InterviewRecord> insert = record -> 1;
    private String existing;
    private final String key = AiSingleFlightKeyBuilder.recordKey("session", "q", "a");
    private final AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext();
    private InterviewService service;

    @EnableAsync
    static class AsyncConfig {}

    @BeforeEach
    void setup() {
        var tx =
                new TransactionTemplate(
                        new PlatformTransactionManager() {
                            public TransactionStatus getTransaction(
                                    TransactionDefinition definition) {
                                assertTrue(
                                        Thread.currentThread().getName().startsWith("async-task-"));
                                events.add("begin");
                                return new SimpleTransactionStatus();
                            }

                            public void commit(TransactionStatus status) {
                                events.add("commit");
                            }

                            public void rollback(TransactionStatus status) {
                                events.add("rollback");
                            }
                        });
        var mapper =
                (InterviewRecordMapper)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {InterviewRecordMapper.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "insert" -> {
                                                events.add("insert");
                                                yield insert.applyAsInt((InterviewRecord) args[0]);
                                            }
                                            case "findSavedEvaluation" -> {
                                                assertArrayEquals(new Object[] {7L, key}, args);
                                                events.add("read");
                                                yield existing;
                                            }
                                            default -> throw new AssertionError(method);
                                        });
        context.register(AsyncConfig.class, ThreadPoolConfig.class);
        context.registerBean(
                InterviewService.class, () -> new InterviewService(mapper, tx, metrics));
        context.refresh();
        service = context.getBean(InterviewService.class);
    }

    @AfterEach
    void close() {
        context.close();
    }

    private CompletableFuture<String> save() {
        return service.saveRecordAsync(7L, "session", 8, "new", key);
    }

    @Test
    void retriesTransientFailureOnlyAfterRollback() throws Exception {
        insert =
                record -> {
                    if (events.size() == 2) {
                        throw new CannotAcquireLockException("busy");
                    }
                    assertEquals(key, record.getIdempotencyKey());
                    assertEquals("session", record.getSessionId());
                    return 1;
                };
        assertEquals("new", save().get(3, TimeUnit.SECONDS));
        assertEquals(List.of("begin", "insert", "rollback", "begin", "insert", "commit"), events);
        assertEquals(1, metrics.get("interview_save_retries_total").counter().count());
        assertEquals(1, saves("inserted"));
        assertEquals(0, saves("failed"));
    }

    @Test
    void persistentLockFailureStopsAfterTwoAttempts() {
        insert =
                record -> {
                    throw new CannotAcquireLockException("busy");
                };
        var error = assertThrows(ExecutionException.class, () -> save().get(3, TimeUnit.SECONDS));
        assertInstanceOf(CannotAcquireLockException.class, error.getCause());
        assertEquals(List.of("begin", "insert", "rollback", "begin", "insert", "rollback"), events);
        assertEquals(1, metrics.get("interview_save_retries_total").counter().count());
        assertEquals(1, saves("failed"));
        assertEquals(0, saves("inserted"));
    }

    private double saves(String result) {
        return metrics.counter("interview_save_total", "result", result).count();
    }

    @Test
    void zeroAffectedRowsIsRolledBackWithoutRetry() {
        insert = record -> 0;
        var error = assertThrows(ExecutionException.class, () -> save().get(3, TimeUnit.SECONDS));
        assertInstanceOf(IllegalStateException.class, error.getCause());
        assertEquals(List.of("begin", "insert", "rollback"), events);
        assertEquals(0, saves("inserted"));
        assertEquals(1, saves("failed"));
    }

    @Test
    void retryCanRecoverByReadingACurrentlyCommittedDuplicate() throws Exception {
        existing = "committed";
        insert =
                record -> {
                    if (events.size() == 2) throw new CannotAcquireLockException("busy");
                    throw new DuplicateKeyException("committed by another request");
                };
        assertEquals(existing, save().get(3, TimeUnit.SECONDS));
        assertEquals(
                List.of("begin", "insert", "rollback", "begin", "insert", "rollback", "read"),
                events);
        assertEquals(1, metrics.get("interview_save_retries_total").counter().count());
        assertEquals(1, saves("duplicate"));
        assertEquals(0, saves("failed"));
        assertEquals(0, saves("inserted"));
    }

    @Test
    void duplicateReturnsOriginalAfterRollback() throws Exception {
        existing = "first";
        insert =
                record -> {
                    throw new DuplicateKeyException("conflict");
                };
        assertEquals("first", save().get(3, TimeUnit.SECONDS));
        assertEquals(List.of("begin", "insert", "rollback", "read"), events);
    }

    @Test
    void unrelatedUniqueConflictIsNotSuccess() {
        insert =
                record -> {
                    throw new DuplicateKeyException("other");
                };
        var error = assertThrows(ExecutionException.class, () -> save().get(3, TimeUnit.SECONDS));
        assertInstanceOf(DuplicateKeyException.class, error.getCause());
        assertEquals(List.of("begin", "insert", "rollback", "read"), events);
        assertEquals(1, saves("failed"));
        assertEquals(0, saves("duplicate"));
    }

    @Test
    void stoppedPoolRejectsInsteadOfDroppingOrRunningOnCaller() {
        context.getBean("asyncExecutor", ThreadPoolTaskExecutor.class).shutdown();
        assertThrows(RejectedExecutionException.class, this::save);
        assertTrue(events.isEmpty());
    }

    @Test
    void recordKeyScopesSessionAndFramesFields() {
        assertEquals(64, key.length());
        assertEquals(key, AiSingleFlightKeyBuilder.recordKey("session", "q", "a"));
        assertNotEquals(key, AiSingleFlightKeyBuilder.recordKey("other", "q", "a"));
        assertNotEquals(
                AiSingleFlightKeyBuilder.evaluationKey("a|b", "c"),
                AiSingleFlightKeyBuilder.evaluationKey("a", "b|c"));
    }
}
