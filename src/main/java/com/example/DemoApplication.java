package com.example;

import com.example.model.AiMode;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

@EnableAsync
@SpringBootApplication
public class DemoApplication {
    public static void main(String[] args) {
        SpringApplication app = new SpringApplication(DemoApplication.class);
        app.addInitializers(context -> validateSettings(context.getEnvironment()));
        app.run(args);
    }

    @Bean
    public AiMode aiMode(Environment env) {
        return AiMode.from(env);
    }

    // 在创建数据库和 Redis 客户端之前检查配置。只报告字段名，避免把配置值写进日志。
    static void validateSettings(Environment env) {
        List<String> missing = new ArrayList<>();
        if (!StringUtils.hasText(env.getProperty("spring.datasource.password"))) {
            missing.add("SPRING_DATASOURCE_PASSWORD");
        }
        if (AiMode.from(env) == AiMode.REAL
                && !StringUtils.hasText(env.getProperty("spring.ai.openai.api-key"))) {
            missing.add("DEEPSEEK_API_KEY");
        }
        for (String name : List.of("JWT_SECRET_BASE64", "DEMO_LOGIN_PASSWORD")) {
            if (!StringUtils.hasText(env.getProperty(name))) missing.add(name);
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException(
                    "Missing required settings: " + String.join(", ", missing));
        }
    }
}
