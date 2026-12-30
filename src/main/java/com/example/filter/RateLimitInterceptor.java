package com.example.filter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Collections;

@Slf4j
@Component
@ConditionalOnProperty(
        name = "ai.guard.rate-limit.enable",
        havingValue = "true",
        matchIfMissing = true)
public class RateLimitInterceptor implements HandlerInterceptor {
    @Value("${ai.guard.rate-limit.max-requests-per-second:10}")
    private int maxRequestsPerSecond = 10;

    private final StringRedisTemplate redisTemplate;
    private final DefaultRedisScript<Long> limitScript;

    public RateLimitInterceptor(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
        this.limitScript = new DefaultRedisScript<>();
        this.limitScript.setLocation(new ClassPathResource("scripts/rate_limit.lua"));
        this.limitScript.setResultType(Long.class);
    }

    @Override
    public boolean preHandle(
            HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        // SSE 结束时 MVC 会再次派发原请求，跳过重复计数。
        if (request.getDispatcherType() == jakarta.servlet.DispatcherType.ASYNC) {
            return true;
        }
        // JWT 拦截器先执行。缺少用户身份时按来源 IP 限流。
        Object userIdAttr = request.getAttribute("userId");
        String rateKey;
        if (userIdAttr != null) {
            rateKey = "rate:user:" + userIdAttr;
        } else {
            String ip = request.getRemoteAddr();
            rateKey = "rate:ip:" + ip;
        }

        Long result =
                redisTemplate.execute(
                        limitScript,
                        Collections.singletonList(rateKey),
                        String.valueOf(maxRequestsPerSecond),
                        "1");

        if (result == null || result == 0) {
            log.warn("【限流】key={} 触发限流", rateKey);
            response.setStatus(429);
            response.setHeader("Retry-After", "1");
            response.setContentType("application/json;charset=UTF-8");

            response.getWriter()
                    .write(
                            """
                    {"code":429,"message":"请求过于频繁，请稍后再试"}""");
            return false;
        }
        return true;
    }
}
