package com.example.model;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Locale;

public record InterviewPlan(String role, String level, String focus, int count) {
    public static final InterviewPlan DEFAULT = new InterviewPlan("Java 后端", "校招", "综合面试", 3);

    public InterviewPlan {
        if (!List.of("Java 后端", "前端", "测试开发").contains(role)
                || !List.of("实习", "校招", "初级", "中级").contains(level)
                || !List.of("项目深挖", "基础八股", "综合面试").contains(focus)
                || !List.of(3, 5, 10).contains(count))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }

    public String cacheInput(String text) {
        return "questions-v2|" + role + "|" + level + "|" + focus + "|" + count + "|" + text;
    }

    public record Analysis(List<String> skills, List<String> projects, List<String> topics) {}

    public static Analysis analyze(String text) {
        String normalized = text.toLowerCase(Locale.ROOT);
        List<String> skills =
                List.of(
                                "Spring Boot",
                                "Spring AI",
                                "MySQL",
                                "Redis",
                                "Kafka",
                                "Vue",
                                "React",
                                "TypeScript",
                                "Python",
                                "Docker",
                                "JMeter",
                                "Selenium")
                        .stream()
                        .filter(s -> normalized.contains(s.toLowerCase(Locale.ROOT)))
                        .collect(
                                java.util.stream.Collectors.toCollection(java.util.ArrayList::new));
        if (java.util.regex.Pattern.compile(
                        "\\bjava(?:\\b|\\d)", java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(text)
                .find()) skills.add("Java");
        var projects =
                text.lines()
                        .map(String::strip)
                        .filter(
                                s ->
                                        s.matches(
                                                "(?i).*(项目|平台|系统|project|platform|service|built |implemented |developed ).*"))
                        .map(s -> s.substring(0, Math.min(86, s.length())))
                        .distinct()
                        .limit(3)
                        .toList();
        var topics =
                skills.stream()
                        .map(
                                skill ->
                                        switch (skill) {
                                            case "Redis" -> "缓存一致性与并发回源";
                                            case "MySQL" -> "索引、事务与慢查询";
                                            case "Vue", "React" -> "组件状态与渲染性能";
                                            case "Java" -> "线程池与并发控制";
                                            default -> skill + " 的选型和故障处理";
                                        })
                        .limit(4)
                        .toList();
        return new Analysis(skills, projects, topics);
    }
}
