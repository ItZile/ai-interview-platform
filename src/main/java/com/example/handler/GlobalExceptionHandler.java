package com.example.handler;

import com.example.common.Result;
import com.example.guard.AiGuardException;

import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {
    @ExceptionHandler(AiGuardException.class)
    public ResponseEntity<Result<Void>> handleAiGuardException(AiGuardException e) {
        log.warn("AI护栏拦截：stage={}, code={}", e.getStage(), e.getErrorCode());

        HttpStatus status =
                switch (e.getErrorCode()) {
                    case AI_TIMEOUT -> HttpStatus.GATEWAY_TIMEOUT;
                    case AI_OVERLOADED, AI_CIRCUIT_OPEN -> HttpStatus.SERVICE_UNAVAILABLE;
                    case AI_UNAVAILABLE -> HttpStatus.BAD_GATEWAY;
                };

        return ResponseEntity.status(status).body(Result.error(status.value(), e.getMessage()));
    }

    @ExceptionHandler(RuntimeException.class)
    public Result<Void> handleRuntimeException(RuntimeException e) {
        log.warn("业务异常类型 {}", e.getClass().getSimpleName());
        return Result.error(500, "请求处理失败，请稍后再试");
    }

    @ExceptionHandler(Exception.class)
    public Result<Void> handleException(Exception e) {
        log.error("系统异常", e);
        return Result.error(500, "系统繁忙，请稍后再试");
    }
}
