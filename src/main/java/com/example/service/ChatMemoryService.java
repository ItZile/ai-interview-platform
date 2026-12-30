package com.example.service;

import com.example.model.AiMode;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class ChatMemoryService {
    private final StringRedisTemplate redis;
    private final AiMode mode;
    private static final DefaultRedisScript<Long> APPEND =
            new DefaultRedisScript<>(
                    """
            redis.call('rpush', KEYS[1], ARGV[1], ARGV[2])
            redis.call('ltrim', KEYS[1], -10, -1)
            return redis.call('expire', KEYS[1], 7200)
            """,
                    Long.class);

    public ChatMemoryService(StringRedisTemplate redis, AiMode mode) {
        this.redis = redis;
        this.mode = mode;
    }

    private String key(long userId, String thread) {
        return mode.chatKey("v2:" + userId + ":" + thread);
    }

    public void saveTurn(long userId, String thread, String user, String assistant) {
        redis.execute(
                APPEND, List.of(key(userId, thread)), "user:" + user, "assistant:" + assistant);
    }

    public List<String> getHistory(long userId, String thread) {
        return redis.opsForList().range(key(userId, thread), -10, -1);
    }
}
