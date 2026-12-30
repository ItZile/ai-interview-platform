package com.example.service;

import com.example.guard.AiErrorCode;
import com.example.guard.AiGuardException;
import com.example.guard.AiStage;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

public record Evaluation(
        int technicalScore, int expressionScore, int logicScore, String suggestion) {
    private static final ObjectMapper JSON =
            new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    public int average() {
        return (technicalScore + expressionScore + logicScore) / 3;
    }

    public static Evaluation parse(String raw) {
        try {
            String text = raw.strip().replaceFirst("^```(?:json)?", "").replaceFirst("```$", "");
            JsonNode root = JSON.readTree(text);
            String advice = root.path("suggestion").textValue();
            if (advice == null || advice.isBlank()) {
                throw new IllegalArgumentException();
            }
            return new Evaluation(
                    score(root, "technicalScore"),
                    score(root, "expressionScore"),
                    score(root, "logicScore"),
                    advice);
        } catch (Exception invalid) {
            throw new AiGuardException(
                    AiErrorCode.AI_UNAVAILABLE, AiStage.ANSWER_EVALUATE.name(), "模型返回的评分不完整，请重新提交");
        }
    }

    private static int score(JsonNode root, String field) {
        JsonNode value = root.path(field);
        if (!value.isIntegralNumber()
                || !value.canConvertToInt()
                || value.intValue() < 1
                || value.intValue() > 10) {
            throw new IllegalArgumentException();
        }
        return value.intValue();
    }
}
