package com.example.model;

import reactor.core.publisher.Flux;

import java.util.List;

/** 只有模型生成这一环可替换，缓存、校验、分片发送与保存由业务层统一处理。 */
public interface InterviewModel {
    String questions(String resume);

    default String questions(String resume, InterviewPlan plan) {
        return questions(resume);
    }

    String evaluate(String question, String answer);

    Flux<String> streamEvaluation(String question, String answer);

    Flux<String> chat(List<String> history);
}
