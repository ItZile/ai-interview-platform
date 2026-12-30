package com.example.config;

import com.example.filter.RateLimitInterceptor;
import com.example.interceptor.JwtInterceptor;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.handler.MappedInterceptor;

@Slf4j
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {
    // 容器探针只读取聚合健康状态，指标端点仍需登录。
    private static final String[] PUBLIC_PATHS = {
        "/",
        "/user/login",
        "/index.html",
        "/assets/**",
        "/static/**",
        "/error",
        "/actuator/health",
        "/ai/mode"
    };

    // 限流关闭时容器中没有对应的拦截器。
    private final ObjectProvider<RateLimitInterceptor> rateLimitInterceptorProvider;

    public WebMvcConfig(ObjectProvider<RateLimitInterceptor> rateLimitInterceptorProvider) {
        this.rateLimitInterceptorProvider = rateLimitInterceptorProvider;
    }

    // 普通 MVC 与 Actuator 分别注册路由，共享同一个身份校验拦截器。
    @Bean
    public MappedInterceptor jwtMapping(JwtInterceptor jwtInterceptor) {
        return new MappedInterceptor(new String[] {"/**"}, PUBLIC_PATHS, jwtInterceptor);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        RateLimitInterceptor rateLimitInterceptor = rateLimitInterceptorProvider.getIfAvailable();
        if (rateLimitInterceptor == null) {
            log.warn("【限流】已关闭（ai.guard.rate-limit.enable=false），仅用于压测取纯单飞数据");
            return;
        }
        registry.addInterceptor(rateLimitInterceptor)
                .addPathPatterns("/**")
                .excludePathPatterns(PUBLIC_PATHS)
                .order(2);
    }
}
