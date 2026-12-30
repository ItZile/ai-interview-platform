package com.example.model;

import com.example.service.Evaluation;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

@Component
@Profile("mock")
public class MockInterviewModel implements InterviewModel {
    private static final Pattern NUMBER = Pattern.compile("\\d+");
    private final ObjectMapper mapper;

    public MockInterviewModel(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public String questions(String resume) {
        String text = resume.toLowerCase(Locale.ROOT);
        if (text.contains("redis") || text.contains("缓存")) {
            return """
                    1. 项目中哪些数据适合放进 Redis？你如何设计缓存键和过期时间？
                    2. 热点键过期时，怎样避免大量请求同时查询数据库？
                    3. 怎样用冷缓存压测验证请求合并有效？你会记录哪些指标？""";
        }
        if (text.contains("mysql") || text.contains("sql") || text.contains("数据库")) {
            return """
                    1. 选一条项目中最常用的查询，解释你如何设计 MySQL 索引。
                    2. 数据量增长后，如何通过执行计划判断查询变慢的原因？
                    3. 两个请求并发创建同一条记录，怎样保证只写入一次？""";
        }
        return """
                1. 介绍简历中你最熟悉的项目，你负责了哪部分？
                2. 项目遇到的主要瓶颈是什么？为什么选择现在的方案？
                3. 如何用一组可复现的实验衡量优化效果？""";
    }

    @Override
    public String questions(String resume, InterviewPlan plan) {
        if (plan.equals(InterviewPlan.DEFAULT)) return questions(resume);
        String topic =
                switch (plan.role()) {
                    case "前端" -> "页面渲染与接口请求";
                    case "测试开发" -> "接口自动化与回归测试";
                    default ->
                            resume.toLowerCase(Locale.ROOT).contains("redis")
                                    ? "Redis 缓存"
                                    : "服务端接口";
                };
        String scenario =
                switch (plan.level()) {
                    case "实习" -> "在课程项目中";
                    case "校招" -> "结合简历中的项目";
                    case "初级" -> "在日常迭代中";
                    default -> "面对生产环境的突发流量";
                };
        var prompts =
                List.of(
                        "最重要的工作原理是什么？",
                        "常见的故障有哪些？",
                        "如何设计可复现的验证？",
                        "如何处理超时和重试？",
                        "怎样避免重复操作？",
                        "核心性能指标有哪些？",
                        "如何定位最慢的步骤？",
                        "如何应对依赖不可用？",
                        "有哪些可替代方案？",
                        "如何评估优化是否值得上线？");
        String direction =
                switch (plan.focus()) {
                    case "项目深挖" -> "以你实际负责的模块为例，";
                    case "基础八股" -> "从基础原理出发，";
                    default -> "结合原理和实践，";
                };
        var result = new StringBuilder();
        for (int i = 0; i < plan.count(); i++)
            result.append(i + 1)
                    .append(". ")
                    .append(scenario)
                    .append("，")
                    .append(direction)
                    .append(topic)
                    .append(prompts.get(i))
                    .append("\n");
        return result.toString().strip();
    }

    @Override
    public String evaluate(String question, String answer) {
        String text = answer.strip().toLowerCase(Locale.ROOT);
        boolean mechanism =
                text.contains("锁")
                        || text.contains("索引")
                        || text.contains("事务")
                        || text.contains("重试")
                        || text.contains("lock")
                        || text.contains("index");
        boolean evidence = NUMBER.matcher(text).find();
        boolean reason =
                text.contains("因此")
                        || text.contains("因为")
                        || text.contains("避免")
                        || text.contains("所以")
                        || text.contains("because");
        int detail = Math.min(3, text.length() / 35);
        String tip;
        if (!mechanism) {
            tip = "先说明一个具体机制，例如锁或唯一索引如何处理并发请求。";
        } else if (!reason) {
            tip = "再解释选择这个方案的原因，以及它解决了什么问题。";
        } else if (!evidence) {
            String focus = "优化前后的响应时间";
            if (question.contains("Redis")) {
                focus = "缓存命中率和回源次数";
            } else if (question.contains("MySQL")) {
                focus = "扫描行数和查询耗时";
            }
            tip = "补充一组数据，对比" + focus + "。";
        } else {
            tip = "已提及机制、因果和数字。建议说明测量条件，并补充失败时的处理策略。";
        }
        var score =
                new Evaluation(
                        3 + detail + (mechanism ? 3 : 0),
                        4 + detail + (evidence ? 2 : 0),
                        4 + (reason ? 3 : 0) + (evidence ? 2 : 0),
                        "【模拟评分】" + tip);
        try {
            return mapper.writeValueAsString(score);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("模拟评分序列化失败", error);
        }
    }

    @Override
    public Flux<String> streamEvaluation(String question, String answer) {
        return chunks(evaluate(question, answer));
    }

    @Override
    public Flux<String> chat(List<String> history) {
        boolean repeated =
                history.stream().anyMatch(line -> line.startsWith("assistant:"))
                        || (history.size() > 1 && !history.get(0).startsWith("原题："));
        String topic =
                history.stream().anyMatch(line -> line.toLowerCase(Locale.ROOT).contains("redis"))
                        ? "Redis 热点键失效"
                        : "高并发下的重复提交";
        return chunks(
                "【模拟追问】"
                        + (repeated ? "接着上一轮，" : "")
                        + "以"
                        + topic
                        + "为例，"
                        + (repeated ? "如果处理超时，你会如何验证兜底方案？" : "你会怎么复现问题并衡量解决效果？"));
    }

    private static Flux<String> chunks(String text) {
        int size = 9;
        return Flux.range(0, (text.length() + size - 1) / size)
                .map(i -> text.substring(i * size, Math.min(text.length(), (i + 1) * size)))
                .delayElements(Duration.ofMillis(110));
    }
}
