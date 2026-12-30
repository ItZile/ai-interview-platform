package com.example.controller;

import com.example.common.Result;
import com.example.guard.AiErrorCode;
import com.example.guard.AiGuardException;
import com.example.guard.AiSingleFlightKeyBuilder;
import com.example.guard.AiStage;
import com.example.model.AiMode;
import com.example.service.AiService;
import com.example.service.Evaluation;
import com.example.service.InterviewService;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@RestController
@RequestMapping("/interview")
public class InterviewController {
    private final AiService aiService;
    private final InterviewService interviewService;
    private final Executor streamExecutor;
    private final AiMode mode;

    public InterviewController(
            AiMode mode,
            AiService aiService,
            InterviewService interviewService,
            @Qualifier("evaluationStreamExecutor") Executor streamExecutor) {
        this.aiService = aiService;
        this.mode = mode;
        this.interviewService = interviewService;
        this.streamExecutor = streamExecutor;
    }

    @PostMapping("/evaluate")
    public Result<String> evaluate(
            @RequestParam(defaultValue = "default") String sessionId,
            @RequestParam(defaultValue = "") String question,
            @RequestParam(defaultValue = "") String userAnswer,
            @RequestAttribute("userId") Long userId) {
        validateSession(sessionId);
        String result = aiService.evaluateAnswer(question, userAnswer);
        return Result.success(save(userId, sessionId, question, userAnswer, result));
    }

    @PostMapping(value = "/evaluate/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @RequestParam(defaultValue = "default") String sessionId,
            @RequestParam String question,
            @RequestParam String userAnswer,
            @RequestAttribute("userId") Long userId) {
        validateSession(sessionId);
        SseEmitter emitter = new SseEmitter(100_000L);
        AtomicBoolean closed = new AtomicBoolean();
        emitter.onCompletion(() -> closed.set(true));
        emitter.onTimeout(() -> closed.set(true));
        emitter.onError(error -> closed.set(true));
        try {
            streamExecutor.execute(
                    () ->
                            streamEvaluation(
                                    emitter, closed, userId, sessionId, question, userAnswer));
        } catch (RejectedExecutionException busy) {
            throw new AiGuardException(
                    AiErrorCode.AI_OVERLOADED, AiStage.ANSWER_EVALUATE.name(), "评分请求过多");
        }
        return emitter;
    }

    private void streamEvaluation(
            SseEmitter emitter,
            AtomicBoolean closed,
            Long userId,
            String sessionId,
            String question,
            String userAnswer) {
        try {
            String result =
                    aiService.evaluateAnswer(
                            question,
                            userAnswer,
                            chunk -> send(emitter, closed, "delta", Map.of("text", chunk)));
            String saved = save(userId, sessionId, question, userAnswer, result);
            send(emitter, closed, "done", Evaluation.parse(saved));
        } catch (SaveFailure e) {
            send(
                    emitter,
                    closed,
                    "error",
                    Map.of("code", "SAVE_UNCONFIRMED", "message", e.getMessage()));
        } catch (AiGuardException e) {
            send(
                    emitter,
                    closed,
                    "error",
                    Map.of("code", e.getErrorCode(), "message", e.getMessage()));
        } catch (RuntimeException e) {
            log.warn("流式评分失败", e);
            send(
                    emitter,
                    closed,
                    "error",
                    Map.of("code", "EVALUATION_FAILED", "message", "评分失败，请稍后重试"));
        } finally {
            if (closed.compareAndSet(false, true)) {
                emitter.complete();
            }
        }
    }

    private String save(Long userId, String sessionId, String question, String answer, String raw) {
        Evaluation score = Evaluation.parse(raw);
        String key = AiSingleFlightKeyBuilder.recordKey(sessionId, question, answer, mode);
        try {
            // 超时仅停止等待，后台事务可能已提交。客户端使用同一会话重试即可。
            return interviewService
                    .saveRecordAsync(userId, sessionId, score.average(), raw, key)
                    .get(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new SaveFailure(interrupted);
        } catch (ExecutionException
                | TimeoutException
                | RejectedExecutionException
                | CancellationException failure) {
            log.warn("未能确认评分保存", failure);
            throw new SaveFailure(failure);
        }
    }

    private static class SaveFailure extends RuntimeException {
        SaveFailure(Throwable cause) {
            super("未能确认评分已保存，请在当前会话中重新提交", cause);
        }
    }

    @ExceptionHandler(SaveFailure.class)
    public ResponseEntity<Result<Void>> saveFailure(SaveFailure failure) {
        return ResponseEntity.status(503).body(Result.error(503, failure.getMessage()));
    }

    private static class InvalidSession extends RuntimeException {}

    private void validateSession(String sessionId) {
        if (sessionId.isBlank() || sessionId.length() > 64) {
            throw new InvalidSession();
        }
    }

    @ExceptionHandler(InvalidSession.class)
    public ResponseEntity<Result<Void>> invalidSession() {
        return ResponseEntity.badRequest().body(Result.error(400, "会话 ID 不能为空或超过 64 个字符"));
    }

    private void send(SseEmitter emitter, AtomicBoolean closed, String event, Object data) {
        if (closed.get()) {
            return;
        }
        try {
            emitter.send(SseEmitter.event().name(event).data(data, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException disconnected) {
            // 仅停止向此连接写入，其他等待者仍可复用正在生成的评分。
            closed.set(true);
        }
    }
}
