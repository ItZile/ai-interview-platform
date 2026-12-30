package com.example.guard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.model.AiMode;
import com.example.model.MockInterviewModel;
import com.example.service.Evaluation;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

class AiMockModeTest {
    private final MockInterviewModel model = new MockInterviewModel(new ObjectMapper());

    @Test
    void questionsReflectResumeAndAvoidEchoingPrivateText() {
        var questions = model.questions("Private details / redis");
        assertTrue(questions.contains("Redis"));
        assertFalse(questions.contains("Private details"));
        assertTrue(model.questions("SQL").contains("MySQL"));
        assertEquals(3, model.questions("Java").lines().count());
    }

    @Test
    void mockAndRealNeverShareCacheRecordOrHistory() {
        String key = AiSingleFlightKeyBuilder.evaluationKey("q", "a");
        assertEquals(key, AiMode.REAL.cacheKey(key));
        assertNotEquals(key, AiMode.MOCK.cacheKey(key));
        assertTrue(AiMode.MOCK.cacheKey(key).startsWith("ANSWER_EVALUATE:"));
        assertNotEquals(AiMode.REAL.chatKey("s"), AiMode.MOCK.chatKey("s"));
        String mock = AiSingleFlightKeyBuilder.recordKey("s", "q", "a", AiMode.MOCK);
        assertEquals(64, mock.length());
        assertNotEquals(AiSingleFlightKeyBuilder.recordKey("s", "q", "a"), mock);
    }

    @Test
    void deltasReassembleIntoTheSameValidScore() {
        String answer = "使用锁避免 100 个请求重复查询";
        var chunks =
                model.streamEvaluation("Redis", answer).collectList().block(Duration.ofSeconds(6));
        assertTrue(chunks.size() > 1);
        String raw = String.join("", chunks);
        assertEquals(model.evaluate("Redis", answer), raw);
        var score = Evaluation.parse(raw);
        assertTrue(score.suggestion().contains("模拟评分"));
        assertTrue(score.average() > Evaluation.parse(model.evaluate("Redis", "不知道")).average());
    }

    @Test
    void chatUsesPreviousTopic() {
        String result =
                model.chat(List.of("user:Redis", "user:如何验证"))
                        .collectList()
                        .map(parts -> String.join("", parts))
                        .block(Duration.ofSeconds(4));
        assertTrue(result.contains("上一轮"));
        assertTrue(result.contains("Redis"));
    }
}
