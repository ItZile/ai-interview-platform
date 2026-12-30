package com.example.guard;

public enum AiStage {
    RESUME_QUESTION_GEN("简历出题"),
    ANSWER_EVALUATE("答案评分"),
    CHAT_STREAM("流式对话");

    private final String desc;

    AiStage(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }
}
