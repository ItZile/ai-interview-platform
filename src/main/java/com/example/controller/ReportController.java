package com.example.controller;

import com.example.guard.AiSingleFlightKeyBuilder;
import com.example.mapper.InterviewRecordMapper;
import com.example.model.AiMode;
import com.example.service.Evaluation;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

@RestController
@RequestMapping("/interview/reports")
public class ReportController {
    private final JdbcTemplate db;
    private final InterviewRecordMapper records;
    private final ObjectMapper json;
    private final AiMode mode;

    public ReportController(
            JdbcTemplate db, InterviewRecordMapper records, ObjectMapper json, AiMode mode) {
        this.db = db;
        this.records = records;
        this.json = json;
        this.mode = mode;
    }

    public record Row(
            int index,
            String question,
            String answer,
            long date,
            boolean favorite,
            Evaluation score) {}

    public record Report(String session, long started, List<Row> entries) {}

    public record Page(List<Report> reports, boolean more) {}

    private String scope(String key) {
        if (key == null || !key.matches("[a-f0-9]{64}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return AiSingleFlightKeyBuilder.recordKey("private-reports-v1", mode.name(), key, mode);
    }

    @PostMapping
    public boolean save(
            @RequestAttribute("userId") long userId,
            @RequestHeader("X-Workspace") String key,
            @RequestBody Report report)
            throws JsonProcessingException {
        String workspace = scope(key);
        if (report.session() == null
                || !report.session().matches("session_[a-f0-9-]{36}")
                || report.entries() == null
                || report.entries().isEmpty()
                || report.entries().size() > 10
                || report.started() <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var indexes = new HashSet<Integer>();
        var rows = new ArrayList<Row>();
        for (Row row : report.entries()) {
            if (row == null
                    || row.index() < 0
                    || row.index() >= 10
                    || !indexes.add(row.index())
                    || row.date() < report.started()
                    || row.question() == null
                    || row.question().isBlank()
                    || row.question().length() > 4000
                    || row.answer() == null
                    || row.answer().isBlank()
                    || row.answer().length() > 16000)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            String recordKey =
                    AiSingleFlightKeyBuilder.recordKey(
                            report.session(), row.question(), row.answer(), mode);
            String raw = records.findSavedEvaluation(userId, recordKey);
            if (raw == null) throw new ResponseStatusException(HttpStatus.CONFLICT);
            rows.add(
                    new Row(
                            row.index(),
                            row.question(),
                            row.answer(),
                            row.date(),
                            row.favorite(),
                            Evaluation.parse(raw)));
        }
        db.update(
                """
                INSERT INTO interview_report(user_id,workspace,session_id,started,entries) VALUES (?,?,?,?,?)
                ON DUPLICATE KEY UPDATE entries=VALUES(entries),started=VALUES(started)
                """,
                userId,
                workspace,
                report.session(),
                report.started(),
                json.writeValueAsString(rows));
        return true;
    }

    @GetMapping
    public Page list(
            @RequestAttribute("userId") long userId,
            @RequestHeader("X-Workspace") String key,
            @RequestParam(defaultValue = "1") int page) {
        if (page < 1 || page > 100000) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var reports =
                db.query(
                        """
                SELECT session_id,started,entries FROM interview_report
                WHERE user_id=? AND workspace=? ORDER BY id DESC LIMIT 6 OFFSET ?
                """,
                        (rs, i) -> {
                            try {
                                return new Report(
                                        rs.getString(1),
                                        rs.getLong(2),
                                        List.of(json.readValue(rs.getString(3), Row[].class)));
                            } catch (JsonProcessingException e) {
                                throw new SQLException("报告读取失败", e);
                            }
                        },
                        userId,
                        scope(key),
                        (page - 1) * 5);
        return new Page(reports.stream().limit(5).toList(), reports.size() > 5);
    }

    @DeleteMapping("/{session}")
    public boolean delete(
            @RequestAttribute("userId") long userId,
            @RequestHeader("X-Workspace") String key,
            @PathVariable String session) {
        return db.update(
                        "DELETE FROM interview_report WHERE user_id=? AND workspace=? AND session_id=?",
                        userId,
                        scope(key),
                        session)
                == 1;
    }
}
