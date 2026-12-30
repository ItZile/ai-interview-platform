package com.example.model;

import org.springframework.core.env.Environment;

public enum AiMode {
    REAL,
    MOCK;

    public static AiMode from(Environment environment) {
        return environment.matchesProfiles("mock") ? MOCK : REAL;
    }

    // 保持真实模式的现有键不变，第一段仍供指标提取业务阶段。
    public String cacheKey(String key) {
        return this == MOCK ? key + ":mock:v1" : key;
    }

    public String chatKey(String sessionId) {
        return (this == MOCK ? "mock:chat:session:" : "chat:session:") + sessionId;
    }
}
