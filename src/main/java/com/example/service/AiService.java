package com.example.service;

import com.example.guard.AiCallGuardService;
import com.example.guard.AiDistributedDedupService;
import com.example.guard.AiErrorCode;
import com.example.guard.AiGuardException;
import com.example.guard.AiSingleFlightKeyBuilder;
import com.example.guard.AiSingleFlightService;
import com.example.guard.AiStage;
import com.example.model.AiMode;
import com.example.model.InterviewModel;
import com.example.model.InterviewPlan;

import org.springframework.stereotype.Service;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.function.Supplier;

@Service
public class AiService {
    private final InterviewModel model;
    private final AiMode mode;
    private final ChatMemoryService chatMemoryService;
    private final AiCallGuardService aiCallGuardService;
    private final AiSingleFlightService aiSingleFlightService;
    private final AiDistributedDedupService aiDistributedDedupService;

    public AiService(
            InterviewModel model,
            AiMode mode,
            ChatMemoryService chatMemoryService,
            AiCallGuardService aiCallGuardService,
            AiSingleFlightService aiSingleFlightService,
            AiDistributedDedupService aiDistributedDedupService) {
        this.model = model;
        this.mode = mode;
        this.chatMemoryService = chatMemoryService;
        this.aiCallGuardService = aiCallGuardService;
        this.aiSingleFlightService = aiSingleFlightService;
        this.aiDistributedDedupService = aiDistributedDedupService;
    }

    public Flux<String> streamChat(
            long userId, String sessionId, String question, String answer, String message) {
        String thread = AiSingleFlightKeyBuilder.recordKey(sessionId, question, answer, mode);
        return Flux.defer(
                        () -> {
                            var context = new ArrayList<String>();
                            if (!question.isBlank()) {
                                context.add("原题：" + question + "\n候选人原回答：" + answer);
                            }
                            context.addAll(chatMemoryService.getHistory(userId, thread));
                            context.add("user:" + message);
                            var reply = new StringBuilder();
                            // 只在完整结束时追加一对消息。取消和异常不会提交半轮对话。
                            Mono<String> commit =
                                    Mono.<String>fromCallable(
                                                    () -> {
                                                        if (reply.toString().isBlank())
                                                            throw new IllegalStateException(
                                                                    "模型未返回追问");
                                                        chatMemoryService.saveTurn(
                                                                userId,
                                                                thread,
                                                                message,
                                                                reply.toString());
                                                        return null;
                                                    })
                                            .subscribeOn(Schedulers.boundedElastic());
                            return model.chat(context)
                                    .timeout(Duration.ofSeconds(45))
                                    .doOnNext(
                                            chunk -> {
                                                if (reply.length() + chunk.length() > 8000)
                                                    throw new IllegalStateException("追问过长");
                                                reply.append(chunk);
                                            })
                                    .concatWith(commit);
                        })
                .subscribeOn(Schedulers.boundedElastic());
    }

    public String generateQuestions(String resumeText) {
        return generateQuestions(resumeText, InterviewPlan.DEFAULT);
    }

    public String generateQuestions(String resumeText, InterviewPlan plan) {
        String key =
                AiSingleFlightKeyBuilder.build(
                        AiStage.RESUME_QUESTION_GEN, plan.cacheInput(resumeText));

        return executeDeduplicated(
                key, AiStage.RESUME_QUESTION_GEN, () -> model.questions(resumeText, plan));
    }

    public String evaluateAnswer(String question, String userAnswer) {
        return evaluateAnswer(question, userAnswer, null);
    }

    public String evaluateAnswer(String question, String userAnswer, Consumer<String> onDelta) {
        String key =
                AiSingleFlightKeyBuilder.evaluationKey("evaluation-v2|" + question, userAnswer);

        return executeDeduplicated(
                key,
                AiStage.ANSWER_EVALUATE,
                () -> requestEvaluation(question, userAnswer, onDelta));
    }

    // 只有本地执行者访问 Redis，只有锁内仍未命中时才进入调用护栏。
    private String executeDeduplicated(String key, AiStage stage, Callable<String> action) {
        String scopedKey = mode.cacheKey(key);
        Supplier<String> guarded = () -> aiCallGuardService.execute(stage, action);
        return aiSingleFlightService.execute(
                scopedKey, () -> aiDistributedDedupService.execute(scopedKey, guarded));
    }

    private String requestEvaluation(String question, String answer, Consumer<String> onDelta) {
        String result =
                onDelta == null
                        ? model.evaluate(question, answer)
                        : collectEvaluation(model.streamEvaluation(question, answer), onDelta);
        Evaluation.parse(result); // 完整评分通过校验后才能写入共享缓存。
        return result;
    }

    // 在 AI 工作线程消费流，避免在网络事件线程写入 Servlet 响应。
    static String collectEvaluation(Flux<String> chunks, Consumer<String> onDelta) {
        StringBuilder result = new StringBuilder();
        try (var stream = chunks.toStream(8)) {
            stream.forEachOrdered(
                    chunk -> {
                        if (result.length() + chunk.length() > 32768) {
                            throw new AiGuardException(
                                    AiErrorCode.AI_UNAVAILABLE,
                                    AiStage.ANSWER_EVALUATE.name(),
                                    "评分内容过长");
                        }
                        result.append(chunk);
                        onDelta.accept(chunk);
                    });
        } catch (RuntimeException failure) {
            // 已有分片发出时禁止重试，防止两次生成的内容混入同一条流。
            if (result.length() == 0 || failure instanceof AiGuardException) {
                throw failure;
            }
            throw new AiGuardException(
                    AiErrorCode.AI_UNAVAILABLE, AiStage.ANSWER_EVALUATE.name(), "评分生成中断，请重新提交");
        }
        return result.toString();
    }
}
