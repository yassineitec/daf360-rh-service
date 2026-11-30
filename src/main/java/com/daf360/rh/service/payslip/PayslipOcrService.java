package com.daf360.rh.service.payslip;

import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Second way of reading a payslip page, used only when the page has no text layer at all.
 *
 * <p>Real case (2026-11-28): ARX payslips printed through « Microsoft Print to PDF » contain no
 * font and no text operator — every letter, « MATRICULE 206 » included, is drawn as vector
 * paths. {@code PDFTextStripper} then returns an empty page. This service renders the page to a
 * 300 dpi grayscale image and runs the Tesseract command line on it (installed in the Docker
 * image, see Dockerfile). The command line rather than a JNA binding: the runtime image is
 * Alpine (musl), where the Tess4J native bindings are unreliable.
 *
 * <p>Never throws: Tesseract missing, a timeout or a non-zero exit all degrade to
 * {@link Optional#empty()}, and the page stays UNIDENTIFIED exactly as before this fallback.
 */
@Slf4j
@Service
public class PayslipOcrService {

    private static final int DPI = 300;

    private final boolean enabled;
    private final String command;
    private final String languages;
    private final long timeoutSeconds;

    public PayslipOcrService(@Value("${app.payslip.ocr.enabled:true}") boolean enabled,
                             @Value("${app.payslip.ocr.command:tesseract}") String command,
                             @Value("${app.payslip.ocr.languages:fra+eng}") String languages,
                             @Value("${app.payslip.ocr.timeout-seconds:60}") long timeoutSeconds) {
        this.enabled = enabled;
        this.command = command;
        this.languages = languages;
        this.timeoutSeconds = timeoutSeconds;
    }

    /** OCR text of one page (0-based index), or empty when OCR is disabled or failed. */
    public Optional<String> readPage(PDDocument document, int pageIndex) {
        if (!enabled) return Optional.empty();

        Path image = null;
        try {
            BufferedImage rendered = new PDFRenderer(document).renderImageWithDPI(pageIndex, DPI, ImageType.GRAY);
            image = Files.createTempFile("payslip-ocr-", ".png");
            ImageIO.write(rendered, "png", image.toFile());
            return runTesseract(image);
        } catch (IOException e) {
            log.warn("PayslipOcr: OCR impossible pour la page {} — {}", pageIndex + 1, e.getMessage());
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } finally {
            if (image != null) {
                try { Files.deleteIfExists(image); } catch (IOException ignored) { /* temp file */ }
            }
        }
    }

    private Optional<String> runTesseract(Path image) throws IOException, InterruptedException {
        // "stdout" as the output base makes Tesseract print the text instead of writing a file.
        Process process = new ProcessBuilder(List.of(command, image.toString(), "stdout", "-l", languages, "--psm", "3"))
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        // Read before waitFor: a full stdout pipe would otherwise block Tesseract forever.
        byte[] out = process.getInputStream().readAllBytes();
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            log.warn("PayslipOcr: Tesseract n'a pas répondu en {} s", timeoutSeconds);
            return Optional.empty();
        }
        if (process.exitValue() != 0) {
            log.warn("PayslipOcr: Tesseract a échoué (code {})", process.exitValue());
            return Optional.empty();
        }
        String text = new String(out, StandardCharsets.UTF_8);
        return text.isBlank() ? Optional.empty() : Optional.of(text);
    }
}
