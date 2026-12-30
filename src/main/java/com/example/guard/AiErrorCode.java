package com.example.guard;

public enum AiErrorCode {
    AI_CIRCUIT_OPEN("AI 服务熔断中"),
    AI_TIMEOUT("AI 调用超时"),
    AI_OVERLOADED("AI 服务繁忙"),
    AI_UNAVAILABLE("AI 服务不可用");

    private final String desc;

    AiErrorCode(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }
}
