package com.example.controller;

import com.example.guard.AiCallGuardService;
import com.example.guard.AiStage;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@RestController
public class MonitorController {
    private final MeterRegistry metrics;
    private final AiCallGuardService guard;

    public MonitorController(MeterRegistry metrics, AiCallGuardService guard) {
        this.metrics = metrics;
        this.guard = guard;
    }

    private long count(String name, String... tags) {
        return (long)
                metrics.find(name).tags(tags).counters().stream().mapToDouble(Counter::count).sum();
    }

    private Map<String, Object> stage(AiStage stage) {
        String name = stage.name();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("circuit", guard.circuitState(name));
        data.put("calls", count("ai_call_attempts_total", "stage", name));
        data.put("followers", count("ai_singleflight_total", "stage", name, "role", "follower"));
        data.put("locks", count("ai_lock_attempts_total", "stage", name));
        data.put("waits", count("ai_lock_waits_total", "stage", name));
        for (String result : new String[] {"hit", "lock_hit", "miss", "lock_timeout"}) {
            data.put(result, count("ai_cache_total", "stage", name, "result", result));
        }
        var timer = metrics.find("ai_call_latency").tag("stage", name).timer();
        if (timer != null && timer.count() > 0) {
            for (var percentile : timer.takeSnapshot().percentileValues()) {
                double ms = percentile.value(TimeUnit.MILLISECONDS);
                if (Double.isFinite(ms) && ms > 0)
                    data.put("p" + Math.round(percentile.percentile() * 100), Math.round(ms));
            }
        }
        return data;
    }

    @GetMapping("/interview/metrics")
    public Map<String, Object> metrics(@RequestAttribute("userId") long userId) {
        if (userId != 1L) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return Map.of(
                "score",
                stage(AiStage.ANSWER_EVALUATE),
                "questions",
                stage(AiStage.RESUME_QUESTION_GEN),
                "inserted",
                count("interview_save_total", "result", "inserted"),
                "duplicate",
                count("interview_save_total", "result", "duplicate"),
                "failed",
                count("interview_save_total", "result", "failed"));
    }
}
