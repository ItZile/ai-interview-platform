package com.example.controller;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

@RestController
@Profile("mock")
public class SampleResumeController {
    // 页面会把这个 PDF 作为普通文件上传，实际走 PDFBox 提取和后续出题流程。
    @GetMapping(value = "/demo/resume.pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    public byte[] sample() throws IOException {
        try (var document = new PDDocument();
                var bytes = new ByteArrayOutputStream()) {
            var page = new PDPage();
            document.addPage(page);
            try (var content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 14);
                content.newLineAtOffset(60, 720);
                content.showText("Sample resume / Java backend engineer");
                content.newLineAtOffset(0, -32);
                content.showText("Built a product catalog using Spring Boot, Redis and MySQL.");
                content.newLineAtOffset(0, -22);
                content.showText("Reduced database reads by merging concurrent cache misses.");
                content.endText();
            }
            document.save(bytes);
            return bytes.toByteArray();
        }
    }
}
