package com.example.config;

import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;

@Configuration(proxyBeanMethods = false)
@Profile("!mock")
public class AiHttpClientConfig {
    @Bean
    HttpComponentsClientHttpRequestFactory aiRequestFactory() {
        // 由 Spring 在关闭时销毁工厂及连接池。禁止 HTTP 层自行重发 429/503 等响应。
        return new HttpComponentsClientHttpRequestFactory(
                HttpClients.custom().useSystemProperties().disableAutomaticRetries().build());
    }

    @Bean
    RestClientCustomizer disableTransportRetries(HttpComponentsClientHttpRequestFactory factory) {
        // Spring AI 的同步调用使用 Boot 提供的 RestClient.Builder。
        return builder -> builder.requestFactory(factory);
    }
}
