package com.example.controller;

import com.example.model.AiMode;
import com.example.service.AiService;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import reactor.core.publisher.Flux;

@RestController
public class AiController {
    private final AiService aiService;
    private final AiMode mode;

    public AiController(AiService aiService, AiMode mode) {
        this.aiService = aiService;
        this.mode = mode;
    }

    @GetMapping("/ai/mode")
    public AiMode mode() {
        return mode;
    }

    @GetMapping(
            value = "/ai/stream",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE + ";charset=UTF-8")
    public Flux<String> stream(@RequestParam String sessionId, @RequestParam String message) {
        return aiService.streamChat(sessionId, message);
    }
}
