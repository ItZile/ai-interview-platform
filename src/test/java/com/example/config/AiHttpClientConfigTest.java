package com.example.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.web.client.RestClientAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

class AiHttpClientConfigTest {
    @ParameterizedTest
    @ValueSource(ints = {429, 503})
    void onePostProducesOneHttpRequestEvenWhenTheServerIsBusy(int status) throws IOException {
        var calls = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v1/chat/completions",
                exchange -> {
                    try (exchange) {
                        exchange.getRequestBody().readAllBytes();
                        calls.incrementAndGet();
                        exchange.sendResponseHeaders(status, -1);
                    }
                });
        server.start();
        try {
            new ApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(RestClientAutoConfiguration.class))
                    .withUserConfiguration(AiHttpClientConfig.class)
                    .run(
                            context -> {
                                var client =
                                        context.getBean(RestClient.Builder.class)
                                                .baseUrl(
                                                        "http://127.0.0.1:"
                                                                + server.getAddress().getPort())
                                                .build();
                                var error =
                                        assertThrows(
                                                RestClientResponseException.class,
                                                () ->
                                                        client.post()
                                                                .uri("/v1/chat/completions")
                                                                .contentType(
                                                                        MediaType.APPLICATION_JSON)
                                                                .body(Map.of("model", "test"))
                                                                .retrieve()
                                                                .toBodilessEntity());
                                assertEquals(status, error.getStatusCode().value());
                                assertEquals(1, calls.get());
                            });
        } finally {
            server.stop(0);
        }
    }
}
