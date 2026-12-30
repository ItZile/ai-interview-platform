package com.example;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.model.InterviewModel;
import com.example.model.MockInterviewModel;

import org.junit.jupiter.api.Test;
import org.redisson.spring.starter.RedissonAutoConfigurationCustomizer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

@ActiveProfiles("mock")
@SpringBootTest
@AutoConfigureMockMvc
class DemoApplicationTests {
    @Autowired private MockMvc mvc;

    @TestConfiguration
    static class LocalTestConfig {
        // 仅验证应用装配和建连前的请求处理，真实数据读写由 Compose 集成测试覆盖。
        @Bean
        RedissonAutoConfigurationCustomizer lazyRedisson() {
            return config -> config.setLazyInitialization(true);
        }
    }

    @DynamicPropertySource
    static void demoSettings(DynamicPropertyRegistry properties) {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        String key = Base64.getEncoder().encodeToString(bytes);
        String password = UUID.randomUUID().toString();
        properties.add("JWT_SECRET_BASE64", () -> key);
        properties.add("DEMO_LOGIN_PASSWORD", () -> password);
        properties.add("spring.ai.openai.api-key", () -> "");
    }

    @Test
    void mockProfileSelectsLocalModelWithoutApiKey(@Autowired InterviewModel model)
            throws Exception {
        assertInstanceOf(MockInterviewModel.class, model);
        mvc.perform(get("/ai/mode"))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Trace-Id"))
                .andExpect(content().string("\"MOCK\""));
    }

    @Test
    void interviewPageAndItsAssetsArePublic() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                getClass().getResource("/static/index.html") != null, "Build frontend first");
        mvc.perform(get("/")).andExpect(status().isOk());
        for (String path :
                new String[] {
                    "/index.html",
                    "/assets/logo.svg",
                    "/assets/interviewer.svg",
                    "/assets/upload.svg"
                }) {
            mvc.perform(get(path)).andExpect(status().isOk());
        }
    }

    @Test
    void applicationAndMetricsRequireLogin() throws Exception {
        mvc.perform(get("/demo/resume.pdf")).andExpect(status().isUnauthorized());
        mvc.perform(get("/hello")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());
    }
}
