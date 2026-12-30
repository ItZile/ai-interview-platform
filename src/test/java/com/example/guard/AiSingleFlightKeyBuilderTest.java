package com.example.guard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AiSingleFlightKeyBuilderTest {
    @Test
    @DisplayName("同一份简历重复出题使用相同的键")
    void sameResumeProducesSameKey() {
        String key = AiSingleFlightKeyBuilder.build(AiStage.RESUME_QUESTION_GEN, "Java 项目");
        assertEquals(key, AiSingleFlightKeyBuilder.build(AiStage.RESUME_QUESTION_GEN, "Java 项目"));
        assertTrue(key.matches("RESUME_QUESTION_GEN:[0-9a-f]{16}"));
    }

    @Test
    @DisplayName("阶段前缀区分相同文本的不同用途")
    void differentStagesUseDifferentKeys() {
        assertNotEquals(
                AiSingleFlightKeyBuilder.build(AiStage.ANSWER_EVALUATE, "文本"),
                AiSingleFlightKeyBuilder.build(AiStage.RESUME_QUESTION_GEN, "文本"));
    }

    @Test
    @DisplayName("评分键同时依赖问题和答案")
    void evaluationUsesBothFields() {
        String key = AiSingleFlightKeyBuilder.evaluationKey("问题", "答案");
        assertTrue(key.matches("ANSWER_EVALUATE:[0-9a-f]{64}"));
        assertEquals(key, AiSingleFlightKeyBuilder.evaluationKey("问题", "答案"));
        assertNotEquals(key, AiSingleFlightKeyBuilder.evaluationKey("另一个问题", "答案"));
        assertNotEquals(key, AiSingleFlightKeyBuilder.evaluationKey("问题", "另一个答案"));
    }

    @Test
    @DisplayName("落库键同时区分会话和评分内容")
    void recordKeyIncludesSessionAndContent() {
        String key = AiSingleFlightKeyBuilder.recordKey("会话", "问题", "答案");
        assertNotEquals(key, AiSingleFlightKeyBuilder.recordKey("新会话", "问题", "答案"));
        assertNotEquals(key, AiSingleFlightKeyBuilder.recordKey("会话", "问题", "新答案"));
        assertNotEquals(key, AiSingleFlightKeyBuilder.recordKey("会话", "新问题", "答案"));
    }

    @Test
    @DisplayName("同一会话的重复提交生成稳定的记录键")
    void repeatedSubmissionUsesSameRecordKey() {
        String key = AiSingleFlightKeyBuilder.recordKey("会话", "问题", "答案");
        assertTrue(key.matches("[0-9a-f]{64}"));
        assertEquals(key, AiSingleFlightKeyBuilder.recordKey("会话", "问题", "答案"));
    }
}
