package com.example;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.controller.UserController;
import com.example.pojo.User;
import com.example.utils.JwtUtil;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.jsonwebtoken.security.WeakKeyException;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

class DemoConfigTest {
    @Test
    void onlyExplicitMockProfileCanOmitModelKey() {
        String marker = UUID.randomUUID().toString();
        var env =
                new MockEnvironment()
                        .withProperty("spring.datasource.password", marker)
                        .withProperty("JWT_SECRET_BASE64", marker)
                        .withProperty("DEMO_LOGIN_PASSWORD", marker);
        env.setActiveProfiles("mock");
        assertDoesNotThrow(() -> DemoApplication.validateSettings(env));
        env.setActiveProfiles("other");
        assertThrows(IllegalStateException.class, () -> DemoApplication.validateSettings(env));
        env.setActiveProfiles("mock");
        env.setProperty("DEMO_LOGIN_PASSWORD", " ");
        assertThrows(IllegalStateException.class, () -> DemoApplication.validateSettings(env));
    }

    @Test
    void startupReportsMissingNamesOnly() {
        var env = new MockEnvironment().withProperty("spring.datasource.password", " ");
        String marker = UUID.randomUUID().toString();
        env.setProperty("DEMO_LOGIN_PASSWORD", marker);
        var failure =
                assertThrows(
                        IllegalStateException.class, () -> DemoApplication.validateSettings(env));
        assertTrue(failure.getMessage().contains("SPRING_DATASOURCE_PASSWORD"));
        assertTrue(failure.getMessage().contains("DEEPSEEK_API_KEY"));
        assertTrue(failure.getMessage().contains("JWT_SECRET_BASE64"));
        assertFalse(failure.getMessage().contains(marker));
    }

    @Test
    void startupAcceptsConfiguredProperties() {
        String marker = UUID.randomUUID().toString();
        var env =
                new MockEnvironment()
                        .withProperty("spring.datasource.password", marker)
                        .withProperty("spring.ai.openai.api-key", marker)
                        .withProperty("JWT_SECRET_BASE64", marker)
                        .withProperty("DEMO_LOGIN_PASSWORD", marker);
        assertDoesNotThrow(() -> DemoApplication.validateSettings(env));
    }

    private JwtUtil issuer() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return new JwtUtil(Base64.getEncoder().encodeToString(key));
    }

    @Test
    void configuredLoginIssuesTokenForDemoUser() {
        var jwt = issuer();
        var password = UUID.randomUUID().toString();
        var controller = new UserController(null, jwt, password);
        String response = controller.login("admin", password);
        assertTrue(response.contains("Token:"));
        assertEquals(1L, jwt.getUserIdFromToken(response.split("Token:")[1]));
    }

    @Test
    void invalidConfigurationFailsEarly() {
        assertThrows(WeakKeyException.class, () -> new JwtUtil(""));
        assertThrows(IllegalArgumentException.class, () -> new UserController(null, issuer(), " "));
    }

    @Test
    void passwordExcludedFromResponsesAndLogs() throws Exception {
        var user = new User();
        user.setPassword(UUID.randomUUID().toString());
        assertFalse(new ObjectMapper().valueToTree(user).has("password"));
        assertFalse(user.toString().contains(user.getPassword()));
    }
}
