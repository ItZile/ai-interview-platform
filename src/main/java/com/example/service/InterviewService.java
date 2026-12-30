package com.example.service;

import com.example.mapper.InterviewRecordMapper;
import com.example.pojo.InterviewRecord;

import io.micrometer.core.instrument.MeterRegistry;

import lombok.extern.slf4j.Slf4j;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.concurrent.CompletableFuture;

@Slf4j
@Service
public class InterviewService {
    private final InterviewRecordMapper records;
    private final TransactionTemplate transactions;

    private final MeterRegistry metrics;

    public InterviewService(
            InterviewRecordMapper records,
            TransactionTemplate transactions,
            MeterRegistry metrics) {
        this.metrics = metrics;
        this.records = records;
        this.transactions = transactions;
    }

    @Async("asyncExecutor")
    public CompletableFuture<String> saveRecordAsync(
            Long userId, String sessionId, Integer score, String raw, String key) {
        try {
            return CompletableFuture.completedFuture(persist(userId, sessionId, score, raw, key));
        } catch (RuntimeException failure) {
            metrics.counter("interview_save_total", "result", "failed").increment();
            throw failure;
        }
    }

    private String persist(Long userId, String sessionId, Integer score, String raw, String key) {
        for (int attempt = 0; ; attempt++) {
            try {
                // 在异步线程开启事务，每次尝试创建新实体，避免复用回滚前分配的主键。
                transactions.executeWithoutResult(
                        status -> {
                            InterviewRecord record = new InterviewRecord();
                            record.setUserId(userId);
                            record.setSessionId(sessionId);
                            record.setInterviewScore(score);
                            record.setInterviewSuggestions(raw);
                            record.setInterviewStatus("FINISHED");
                            record.setQuestionCount(1);
                            record.setCreateTime(LocalDateTime.now());
                            record.setIdempotencyKey(key);
                            if (records.insert(record) != 1) {
                                throw new IllegalStateException("评分写入行数异常");
                            }
                        });
                metrics.counter("interview_save_total", "result", "inserted").increment();
                return raw;
            } catch (DuplicateKeyException conflict) {
                // 原事务已回滚。仅确认相同用户、相同业务键的冲突，并返回首次提交的评分。
                String saved = records.findSavedEvaluation(userId, key);
                if (saved == null) {
                    throw conflict;
                }
                log.info("【防重落库】复用已保存的评分");
                metrics.counter("interview_save_total", "result", "duplicate").increment();
                return saved;
            } catch (TransientDataAccessException transientFailure) {
                if (attempt > 0) {
                    throw transientFailure;
                }
                metrics.counter("interview_save_retries_total").increment();
                log.warn("评分写入遇到瞬时错误，重试一次");
            }
        }
    }
}
