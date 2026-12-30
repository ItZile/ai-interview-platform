package com.example.guard;

import io.micrometer.core.instrument.MeterRegistry;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Slf4j
@Service
public class AiSingleFlightService {
    private final MeterRegistry metrics;

    private final ConcurrentHashMap<String, CompletableFuture<String>> inFlight =
            new ConcurrentHashMap<>();

    public AiSingleFlightService(MeterRegistry metrics) {
        this.metrics = metrics;
    }

    public String execute(String key, Callable<String> supplier) {
        return execute(key, supplier, Duration.ofSeconds(45));
    }

    String execute(String key, Callable<String> supplier, Duration followerWait) {
        String stage = key.split(":", 2)[0];
        // 同一键只有成功占位的线程执行调用，其他线程等待该 Future。
        CompletableFuture<String> leaderFuture = new CompletableFuture<>();
        CompletableFuture<String> sharedFuture = inFlight.putIfAbsent(key, leaderFuture);

        if (sharedFuture != null) {
            recordRole(stage, "follower");
            log.info("【Single-flight】key={} 命中已有请求，复用结果", key);
            try {
                // 等待者超时不能取消共享任务。
                return sharedFuture.get(followerWait.toNanos(), TimeUnit.NANOSECONDS);
            } catch (TimeoutException e) {
                throw new AiGuardException(AiErrorCode.AI_TIMEOUT, stage, "等待本地共享结果超时");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AiGuardException(AiErrorCode.AI_UNAVAILABLE, stage, "等待本地共享结果被中断");
            } catch (ExecutionException e) {
                throw propagate(e.getCause());
            }
        }

        try {
            recordRole(stage, "leader");
            log.info("【Single-flight】key={} 我是 leader，开始执行", key);
            // 当前线程同步等待，实际模型调用由护栏提交给 aiIoExecutor。
            String result = supplier.call();

            leaderFuture.complete(result);
            return result;
        } catch (Exception | Error failure) {
            // 删除占位无法唤醒已取得 Future 的等待者，必须先通知失败。
            leaderFuture.completeExceptionally(failure);
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw propagate(failure);
        } finally {
            // 按键与实例同时匹配，避免移除后续请求创建的任务。
            inFlight.remove(key, leaderFuture);
            log.info("【Single-flight】key={} 执行完毕，已清理 entry", key);
        }
    }

    private void recordRole(String stage, String role) {
        metrics.counter("ai_singleflight_total", "stage", stage, "role", role).increment();
    }

    private static RuntimeException propagate(Throwable failure) {
        Throwable cause =
                failure instanceof CompletionException && failure.getCause() != null
                        ? failure.getCause()
                        : failure;
        if (cause instanceof Error fatal) {
            throw fatal;
        }
        return cause instanceof RuntimeException runtime ? runtime : new RuntimeException(cause);
    }
}
