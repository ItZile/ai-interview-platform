package com.example.service;

import com.example.model.AiMode;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;

@Service
public class ChatMemoryService {
    private final StringRedisTemplate redisTemplate;
    private final AiMode mode;

    public ChatMemoryService(final StringRedisTemplate redisTemplate, AiMode mode) {
        this.mode = mode;
        this.redisTemplate = redisTemplate;
    }

    public void saveMessage(String sessionId, String role, String content) {
        String key = mode.chatKey(sessionId);
        redisTemplate.opsForList().rightPush(key, role + ":" + content);
        redisTemplate.expire(key, Duration.ofHours(2));
    }

    public List<String> getHistory(String sessionId) {
        // 只读取最近十条；更早的消息仍保留到会话过期。
        return redisTemplate.opsForList().range(mode.chatKey(sessionId), -10, -1);
    }
}
