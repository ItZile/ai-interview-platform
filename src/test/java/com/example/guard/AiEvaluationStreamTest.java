package com.example.guard;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.config.AiGuardProperties;
import com.example.controller.InterviewController;
import com.example.model.AiMode;
import com.example.model.SpringAiInterviewModel;
import com.example.service.AiService;
import com.example.service.Evaluation;
import com.example.service.InterviewService;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import jakarta.servlet.AsyncEvent;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.ResourceAccessException;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.io.IOException;
import java.net.ConnectException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

class AiEvaluationStreamTest {
    private static final String FIRST = "{\"technicalScore\":8,\"expressionScore\":7,";
    private static final String LAST = "\"logicScore\":9,\"suggestion\":\"结合案例\"}";
    private Flux<String> tokens = Flux.just(FIRST, LAST);
    private volatile String cached;
    private volatile Integer saved;
    private boolean rejectSave;
    private final AtomicInteger saveAttempts = new AtomicInteger();
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final ExecutorService streams = Executors.newFixedThreadPool(2);
    private CompletableFuture<String> saveResult;
    private final ExecutorService workers = Executors.newFixedThreadPool(2);
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        ChatModel model =
                new ChatModel() {
                    public ChatResponse call(Prompt prompt) {
                        throw new AssertionError("unexpected sync call");
                    }

                    public Flux<ChatResponse> stream(Prompt prompt) {
                        return tokens.map(
                                text ->
                                        new ChatResponse(
                                                List.of(
                                                        new Generation(
                                                                new AssistantMessage(text)))));
                    }
                };
        var cache =
                new AiDistributedDedupService(null, new SimpleMeterRegistry()) {
                    public String execute(String key, Supplier<String> supplier) {
                        if (cached == null) cached = supplier.get();
                        return cached;
                    }
                };
        var records =
                new InterviewService(null, null, new SimpleMeterRegistry()) {
                    public CompletableFuture<String> saveRecordAsync(
                            Long id, String session, Integer score, String raw, String key) {
                        saveAttempts.incrementAndGet();
                        if (rejectSave) throw new RejectedExecutionException("busy");
                        saved = score;
                        return saveResult == null
                                ? CompletableFuture.completedFuture(raw)
                                : saveResult;
                    }
                };
        var props = new AiGuardProperties();
        var scoring = new AiGuardProperties.StagePolicy();
        scoring.setRetryCount(1);
        props.getStages().put("ANSWER_EVALUATE", scoring);
        var guard = new AiCallGuardService(props, workers, metrics);
        var ai =
                new AiService(
                        new SpringAiInterviewModel(ChatClient.builder(model)),
                        AiMode.REAL,
                        null,
                        guard,
                        new AiSingleFlightService(metrics),
                        cache);
        mvc =
                MockMvcBuilders.standaloneSetup(
                                new InterviewController(AiMode.REAL, ai, records, streams))
                        .build();
    }

    @AfterEach
    void stop() {
        streams.shutdownNow();
        workers.shutdownNow();
    }

    private String stream() throws Exception {
        return finishStream(startStream());
    }

    private MvcResult startStream() throws Exception {
        return mvc.perform(
                        post("/interview/evaluate/stream")
                                .requestAttr("userId", 7L)
                                .param("question", "q")
                                .param("userAnswer", "a"))
                .andExpect(request().asyncStarted())
                .andReturn();
    }

    private String finishStream(MvcResult result) throws Exception {
        result.getAsyncResult(5000);
        return mvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/event-stream"))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void streamsTwoDeltasThenSavesAndReusesFinalResult() throws Exception {
        String events = stream();
        assertEquals(2, events.split("event:delta", -1).length - 1, events);
        assertTrue(events.indexOf("event:done") > events.lastIndexOf("event:delta"), events);
        assertTrue(events.contains("结合案例"), events);
        assertEquals(8, saved);
        String hit = stream();
        assertFalse(hit.contains("event:delta"));
        assertTrue(hit.contains("event:done"));
    }

    private void awaitDelta(MvcResult result) {
        await().atMost(3, TimeUnit.SECONDS)
                .until(
                        () ->
                                result.getResponse()
                                        .getContentAsString(StandardCharsets.UTF_8)
                                        .contains("event:delta"));
    }

    private double attempts() {
        return metrics.counter("ai_call_attempts_total", "stage", "ANSWER_EVALUATE").count();
    }

    @Test
    void firstEventIsVisibleBeforeModelFinishes() throws Exception {
        var tail = Sinks.<String>one();
        tokens = Flux.just(FIRST).concatWith(tail.asMono());
        var request = startStream();
        try {
            awaitDelta(request);
            assertNull(saved);
            assertNull(cached);
        } finally {
            tail.tryEmitValue(LAST);
        }
        assertTrue(finishStream(request).contains("event:done"));
        assertEquals(8, saved);
    }

    @Test
    void leaderDisconnectDoesNotCancelTheFollowersResult() throws Exception {
        var tail = Sinks.<String>one();
        tokens = Flux.just(FIRST).concatWith(tail.asMono());
        var leader = startStream();
        MvcResult follower;
        String partial;
        try {
            awaitDelta(leader);
            follower = startStream();
            var followers =
                    metrics.counter(
                            "ai_singleflight_total",
                            "stage",
                            "ANSWER_EVALUATE",
                            "role",
                            "follower");
            await().atMost(3, TimeUnit.SECONDS).until(() -> followers.count() == 1);
            var context = (MockAsyncContext) leader.getRequest().getAsyncContext();
            var error = new AsyncEvent(context, new IOException("client disconnected"));
            for (var listener : context.getListeners()) listener.onError(error);
            partial = leader.getResponse().getContentAsString(StandardCharsets.UTF_8);
        } finally {
            tail.tryEmitValue(LAST);
        }
        var events = finishStream(follower);
        streams.shutdown();
        assertTrue(streams.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(partial, leader.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertFalse(events.contains("event:delta"));
        assertTrue(events.contains("event:done"), events);
        assertTrue(events.contains("结合案例"), events);
        assertEquals(FIRST + LAST, cached);
        assertEquals(2, saveAttempts.get());
        assertEquals(1, attempts());
    }

    @Test
    void connectionFailureAfterFirstDeltaIsNotRetried() throws Exception {
        var tail = Sinks.<String>one();
        tokens = Flux.just(FIRST).concatWith(tail.asMono());
        var request = startStream();
        try {
            awaitDelta(request);
        } finally {
            tail.tryEmitError(new ResourceAccessException("lost", new ConnectException("lost")));
        }
        String events = finishStream(request);
        assertEquals(1, events.split("event:delta", -1).length - 1, events);
        assertTrue(events.contains("event:error"), events);
        assertFalse(events.contains("event:done"));
        assertNull(cached);
        assertEquals(0, saveAttempts.get());
        assertEquals(1, attempts());
        tokens = Flux.just(FIRST, LAST);
        assertTrue(stream().contains("event:done"));
        assertEquals(2, attempts());
    }

    @Test
    void invalidCompletionDoesNotCacheOrSave() throws Exception {
        tokens = Flux.just(FIRST);
        String events = stream();
        assertTrue(events.contains("event:error"), events);
        assertFalse(events.contains("event:done"));
        assertNull(saved);
        assertNull(cached);
    }

    @Test
    void brokenStreamNeverCommitsPartialScore() throws Exception {
        tokens = Flux.just(FIRST).concatWith(Flux.error(new IllegalStateException("broken")));
        String events = stream();
        assertTrue(events.contains("event:error"));
        assertFalse(events.contains("event:done"));
        assertNull(saved);
        assertNull(cached);
    }

    @Test
    void saveFailureNeverReportsCompletion() throws Exception {
        saveResult = CompletableFuture.failedFuture(new IllegalStateException("db failed"));
        assertSaveUnconfirmed();
    }

    @Test
    void cancelledSaveNeverReportsCompletion() throws Exception {
        saveResult = new CompletableFuture<>();
        saveResult.cancel(false);
        assertSaveUnconfirmed();
    }

    @Test
    void rejectedSaveNeverReportsCompletion() throws Exception {
        rejectSave = true;
        assertSaveUnconfirmed();
    }

    @Test
    void timedOutSaveCanCommitLaterAndBeReusedOnResubmission() throws Exception {
        saveResult =
                new CompletableFuture<>() {
                    @Override
                    public String get(long timeout, TimeUnit unit) throws TimeoutException {
                        assertEquals(5, timeout);
                        assertEquals(TimeUnit.SECONDS, unit);
                        if (!isDone()) throw new TimeoutException();
                        return join();
                    }
                };
        var first = stream();
        assertTrue(first.contains("SAVE_UNCONFIRMED"), first);
        assertFalse(first.contains("event:done"));
        assertTrue(saveResult.complete(FIRST + LAST.replace("结合案例", "首次评分")));
        var retry = stream();
        assertFalse(retry.contains("event:delta"));
        assertTrue(retry.contains("event:done"), retry);
        assertTrue(retry.contains("首次评分"), retry);
        assertEquals(2, saveAttempts.get());
        assertEquals(1, attempts());
    }

    private void assertSaveUnconfirmed() throws Exception {
        String events = stream();
        assertTrue(events.contains("SAVE_UNCONFIRMED"));
        assertFalse(events.contains("event:done"));
        mvc.perform(
                        post("/interview/evaluate")
                                .requestAttr("userId", 7L)
                                .param("question", "q")
                                .param("userAnswer", "a"))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void duplicateReturnsCommittedScore() throws Exception {
        saveResult = CompletableFuture.completedFuture(FIRST + LAST.replace("结合案例", "首次评分"));
        String events = stream();
        assertTrue(events.substring(events.indexOf("event:done")).contains("首次评分"));
    }

    @Test
    void invalidSessionIsRejectedBeforeCallingModel() throws Exception {
        mvc.perform(
                        post("/interview/evaluate/stream")
                                .requestAttr("userId", 7L)
                                .param("sessionId", "x".repeat(65))
                                .param("question", "q")
                                .param("userAnswer", "a"))
                .andExpect(status().isBadRequest());
        assertNull(cached);
    }

    @Test
    void rejectsOutOfRangeAndTrailingContent() {
        assertThrows(
                AiGuardException.class, () -> Evaluation.parse(FIRST + LAST.replace(":9", ":11")));
        assertThrows(AiGuardException.class, () -> Evaluation.parse(FIRST + LAST + "{}"));
    }
}
