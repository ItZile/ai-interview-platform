package com.example.guard;

import com.example.config.AiGuardProperties;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import io.micrometer.core.instrument.MeterRegistry;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Slf4j
@Service
public class AiCallGuardService {
    private final AiGuardProperties properties;
    private final Executor aiIoExecutor;

    // 按业务阶段复用保护组件，分开统计出题和评分的失败率。
    private final ConcurrentMap<String, CircuitBreaker> circuitBreakers = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Bulkhead> bulkheads = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Retry> retries = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, TimeLimiter> timeLimiters = new ConcurrentHashMap<>();
    private final MeterRegistry meterRegistry;

    public AiCallGuardService(
            AiGuardProperties properties,
            @Qualifier("aiIoExecutor") Executor aiIoExecutor,
            MeterRegistry meterRegistry) {
        this.properties = properties;
        this.aiIoExecutor = aiIoExecutor;
        this.meterRegistry = meterRegistry;
    }

    /** 执行带护栏的 AI 调用 */
    public <T> T execute(AiStage stage, Callable<T> action) {
        String stageName = stage.name();

        if (Boolean.FALSE.equals(properties.getEnable())) {
            try {
                return action.call();
            } catch (Exception e) {
                throw classifyException(e, stageName);
            }
        }

        long start = System.currentTimeMillis();
        try {
            // 由内向外装饰，熔断和舱壁拒绝时不会进入重试。
            Callable<T> decorated = () -> callWithTimeout(stageName, action);

            decorated =
                    Retry.decorateCallable(
                            retries.computeIfAbsent(stageName, this::newRetry), decorated);

            decorated =
                    Bulkhead.decorateCallable(
                            bulkheads.computeIfAbsent(stageName, this::newBulkhead), decorated);

            decorated =
                    CircuitBreaker.decorateCallable(
                            circuitBreakers.computeIfAbsent(stageName, this::newCircuitBreaker),
                            decorated);

            T result = decorated.call();

            recordMetrics(stageName, "success", System.currentTimeMillis() - start);
            log.info("【AI护栏】stage={} 成功，耗时={}ms", stageName, System.currentTimeMillis() - start);
            return result;

        } catch (Exception e) {
            AiGuardException guardEx = classifyException(e, stageName);

            recordMetrics(
                    stageName,
                    guardEx.getErrorCode().name().toLowerCase(),
                    System.currentTimeMillis() - start);
            log.warn(
                    "【AI护栏】stage={} 失败，错误={}，耗时={}ms",
                    stageName,
                    guardEx.getErrorCode(),
                    System.currentTimeMillis() - start);
            throw guardEx;
        }
    }

    private void recordMetrics(String stage, String result, long elapsedMs) {
        meterRegistry.counter("ai_call_total", "stage", stage, "result", result).increment();
        meterRegistry
                .timer("ai_call_latency", "stage", stage)
                .record(elapsedMs, TimeUnit.MILLISECONDS);
    }

    // 取消 FutureTask 只能请求中断本地线程，远端可能继续生成。
    private <T> T callWithTimeout(String stageName, Callable<T> action) throws Exception {
        TimeLimiter limiter = timeLimiters.computeIfAbsent(stageName, this::newTimeLimiter);
        FutureTask<T> task =
                new FutureTask<>(
                        () -> {
                            meterRegistry
                                    .counter("ai_call_attempts_total", "stage", stageName)
                                    .increment();
                            return action.call();
                        });
        aiIoExecutor.execute(task);
        try {
            return limiter.executeFutureSupplier(() -> task);
        } catch (InterruptedException interrupted) {
            task.cancel(true);
            throw interrupted;
        }
    }

    public String circuitState(String stage) {
        if (Boolean.FALSE.equals(properties.getEnable())) return "DISABLED";
        var breaker = circuitBreakers.get(stage);
        return breaker == null ? "IDLE" : breaker.getState().name();
    }

    private CircuitBreaker newCircuitBreaker(String stage) {
        CircuitBreakerConfig config =
                CircuitBreakerConfig.custom()
                        .failureRateThreshold(properties.getCircuitFailureRateThreshold())
                        .slidingWindowSize(properties.getCircuitSlidingWindowSize())
                        .waitDurationInOpenState(
                                Duration.ofMillis(properties.getCircuitOpenStateWaitMillis()))
                        .minimumNumberOfCalls(10)
                        // 本地资源不足不计入上游失败率。
                        .ignoreExceptions(
                                BulkheadFullException.class,
                                RejectedExecutionException.class,
                                InterruptedException.class)
                        .build();
        CircuitBreaker cb = CircuitBreaker.of(stage, config);
        cb.getEventPublisher()
                .onStateTransition(
                        e ->
                                log.warn(
                                        "【熔断器】stage={} 状态变化: {} -> {}",
                                        stage,
                                        e.getStateTransition().getFromState(),
                                        e.getStateTransition().getToState()));
        return cb;
    }

    private Bulkhead newBulkhead(String stage) {
        AiGuardProperties.StagePolicy policy = properties.resolveStagePolicy(stage);
        BulkheadConfig config =
                BulkheadConfig.custom()
                        .maxConcurrentCalls(policy.getMaxConcurrentCalls())
                        .maxWaitDuration(Duration.ZERO)
                        .build();
        return Bulkhead.of(stage, config);
    }

    private Retry newRetry(String stage) {
        AiGuardProperties.StagePolicy policy = properties.resolveStagePolicy(stage);
        RetryConfig config =
                RetryConfig.custom()
                        .maxAttempts(policy.getRetryCount() + 1)
                        .waitDuration(Duration.ofMillis(policy.getRetryWaitMillis()))
                        .retryOnException(this::isRetryable)
                        .ignoreExceptions(
                                CallNotPermittedException.class, BulkheadFullException.class)
                        .build();
        return Retry.of(stage, config);
    }

    private TimeLimiter newTimeLimiter(String stage) {
        AiGuardProperties.StagePolicy policy = properties.resolveStagePolicy(stage);
        TimeLimiterConfig config =
                TimeLimiterConfig.custom()
                        .timeoutDuration(Duration.ofMillis(policy.getTimeoutMillis()))
                        .cancelRunningFuture(true)
                        .build();
        return TimeLimiter.of(stage, config);
    }

    /** 仅重试建立连接失败，避免对已发送的付费请求重复提交。 */
    private boolean isRetryable(Throwable t) {
        Throwable cause = unwrap(t);
        return cause instanceof ConnectException || cause instanceof HttpConnectTimeoutException;
    }

    /** 把底层异常分类成业务错误码 */
    private AiGuardException classifyException(Throwable e, String stage) {
        Throwable cause = unwrap(e);
        if (cause instanceof AiGuardException) {
            return (AiGuardException) cause;
        }

        if (cause instanceof CallNotPermittedException) {
            return new AiGuardException(AiErrorCode.AI_CIRCUIT_OPEN, stage, "熔断器已开启，AI 服务暂时不可用");
        }
        if (cause instanceof BulkheadFullException || cause instanceof RejectedExecutionException) {
            return new AiGuardException(AiErrorCode.AI_OVERLOADED, stage, "AI 服务并发已满");
        }
        if (cause instanceof InterruptedException) {
            Thread.currentThread().interrupt();
            return new AiGuardException(AiErrorCode.AI_UNAVAILABLE, stage, "AI 调用被中断");
        }
        if (cause instanceof TimeoutException
                || cause instanceof SocketTimeoutException
                || cause instanceof HttpTimeoutException) {
            return new AiGuardException(AiErrorCode.AI_TIMEOUT, stage, "AI 调用超时");
        }
        return new AiGuardException(AiErrorCode.AI_UNAVAILABLE, stage, "AI 服务异常，请稍后再试");
    }

    /** 展开异步任务和 HTTP 客户端包装的异常。 */
    private Throwable unwrap(Throwable t) {
        Throwable cur = t;
        while ((cur instanceof CompletionException
                        || cur instanceof ExecutionException
                        || cur instanceof ResourceAccessException)
                && cur.getCause() != null) {
            cur = cur.getCause();
        }
        return cur;
    }
}
