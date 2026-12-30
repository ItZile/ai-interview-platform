package com.example.controller;

import com.example.model.InterviewPlan;
import com.example.service.AiService;

import lombok.extern.slf4j.Slf4j;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;

@Slf4j
@RestController
@RequestMapping("/resume")
public class ResumeController {
    private final AiService aiService;

    public ResumeController(AiService aiService) {
        this.aiService = aiService;
    }

    @PostMapping("/analyze")
    public InterviewPlan.Analysis analyze(@RequestParam("file") MultipartFile file) {
        try {
            String text = extractTextFromPdf(file);
            if (!text.isBlank()) return InterviewPlan.analyze(text);
        } catch (IOException ignored) {
            // 不记录 PDF 内容。
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }

    @PostMapping("/upload")
    public ResponseEntity<String> uploadResume(
            @RequestParam("file") MultipartFile file,
            @RequestParam(defaultValue = "Java 后端") String role,
            @RequestParam(defaultValue = "校招") String level,
            @RequestParam(defaultValue = "综合面试") String focus,
            @RequestParam(defaultValue = "3") int count) {
        var plan = new InterviewPlan(role, level, focus, count);
        if (file.isEmpty()) {
            return ResponseEntity.badRequest().body("上传失败，请选择文件");
        }
        try {
            String content = extractTextFromPdf(file);
            log.info("解析出的简历内容长度:{}", content.length());
            if (content.isBlank()) {
                return ResponseEntity.badRequest().body("PDF 未提取到文字，请使用含文本的简历");
            }
            return ResponseEntity.ok(aiService.generateQuestions(content, plan));
        } catch (IOException e) {
            log.warn("简历解析失败，异常类型 {}", e.getClass().getSimpleName());
            return ResponseEntity.badRequest().body("简历解析失败，请检查 PDF 文件");
        }
    }

    private String extractTextFromPdf(MultipartFile file) throws IOException {
        byte[] bytes = file.getBytes();

        try (PDDocument document = Loader.loadPDF(bytes)) {
            PDFTextStripper stripper = new PDFTextStripper();
            return stripper.getText(document);
        }
    }
}
