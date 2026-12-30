package com.example.guard;

import com.example.model.AiMode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

public class AiSingleFlightKeyBuilder {
    /** 为简历出题等单文本请求生成短键。 */
    public static String build(AiStage stage, String payload) {
        String hash = sha256(payload).substring(0, 16);
        return stage.name() + ":" + hash;
    }

    // 长度前缀消除问题和答案内含分隔符时的歧义。
    public static String evaluationKey(String question, String answer) {
        return AiStage.ANSWER_EVALUATE.name() + ":" + sha256(frame(question) + frame(answer));
    }

    /** 记录键额外区分会话，用户隔离由数据库复合唯一索引保证。 */
    public static String recordKey(String sessionId, String question, String answer) {
        return recordKey(sessionId, question, answer, AiMode.REAL);
    }

    public static String recordKey(String sessionId, String question, String answer, AiMode mode) {
        return sha256(frame(sessionId) + mode.cacheKey(evaluationKey(question, answer)));
    }

    private static String frame(String value) {
        return value.length() + ":" + value;
    }

    private static String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new RuntimeException("SHA-256 失败");
        }
    }
}
