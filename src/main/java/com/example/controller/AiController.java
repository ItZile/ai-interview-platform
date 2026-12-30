package com.example.controller;

import com.example.model.AiMode;
import com.example.service.AiService;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import reactor.core.publisher.Flux;

import java.util.Map;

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
    public Flux<String> stream(
            @RequestAttribute("userId") Long userId,
            @RequestParam String sessionId,
            @RequestParam String message) {
        validate(sessionId, message);
        return aiService.streamChat(userId, sessionId, "", "", message);
    }

    @PostMapping(value = "/ai/follow-up", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<Map<String, String>>> followUp(
            @RequestAttribute("userId") Long userId,
            @RequestParam String sessionId,
            @RequestParam String question,
            @RequestParam String answer,
            @RequestParam String message) {
        validate(sessionId, message);
        if (question.isBlank()
                || answer.isBlank()
                || question.length() > 4000
                || answer.length() > 16000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return aiService
                .streamChat(userId, sessionId, question, answer, message)
                .map(text -> frame("delta", text))
                .concatWithValues(frame("done", ""))
                .onErrorReturn(frame("error", "追问中断，请稍后重试。"));
    }

    private static ServerSentEvent<Map<String, String>> frame(String event, String text) {
        return ServerSentEvent.builder(Map.of("text", text)).event(event).build();
    }

    private static void validate(String session, String message) {
        if (session.isBlank()
                || session.length() > 64
                || message.isBlank()
                || message.length() > 4000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }
}
