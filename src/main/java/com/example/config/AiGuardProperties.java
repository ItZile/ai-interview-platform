package com.example.config;

import lombok.Data;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

@Data
@Component
@ConfigurationProperties(prefix = "ai.guard")
public class AiGuardProperties {
    private Boolean enable = true;

    private Integer circuitSlidingWindowSize = 50;

    // 失败率阈值，单位为百分比。
    private Float circuitFailureRateThreshold = 50F;

    private Long circuitOpenStateWaitMillis = 30000L;

    // 按 AiStage 枚举名绑定各阶段的策略。
    private Map<String, StagePolicy> stages = new HashMap<>();

    @Data
    public static class StagePolicy {
        private Long timeoutMillis = 20000L;
        private Integer maxConcurrentCalls = 20;
        // 额外尝试次数，不含首次调用。
        private Integer retryCount = 0;
        private Long retryWaitMillis = 100L;
    }

    public StagePolicy resolveStagePolicy(String stage) {
        return stages.getOrDefault(stage, new StagePolicy());
    }
}
