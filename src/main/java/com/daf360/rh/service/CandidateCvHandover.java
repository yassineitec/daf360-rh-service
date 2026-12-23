package com.daf360.rh.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

/**
 * At hire, the candidate's CV becomes a {@code CV} document of the new employee profile (V166).
 *
 * <p>Both hire paths call it once the profile is committed: the onboarding wizard
 * ({@code OnboardingService.completeProfile}) and the « Embaucher » button
 * ({@code CandidateService.hireCandidate}). The document then follows the profile's own rules —
 * including its SharePoint copy into « {employeeFolder}/Administrative Documents/CV ».
 *
 * <p>The file is COPIED into the profile's folder rather than shared with the candidate: replacing
 * the candidate's CV deletes the old file (CandidateService.uploadCv), which must not take the
 * employee's document with it. The copy has a fixed name per candidate, so a second call finds the
 * same file and {@code registerStagedDocument} (idempotent on profile + type + path) adds no row.
 *
 * <p>Never fails the hire: every problem is logged and answered false.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CandidateCvHandover {

    static final String DOCUMENT_TYPE = "CV";

    private final JdbcTemplate jdbc;
    private final EmployeeDocumentService documentService;

    @Value("${app.storage-path:./uploads/hr}")
    private String storagePath;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean linkToProfile(Long profileId, Long candidateId, Long actorId) {
        if (profileId == null || candidateId == null) return false;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT cv_path, cv_original_name FROM dbo.candidates WHERE id = ?", candidateId);
            if (rows.isEmpty()) return false;
            String cvPath = (String) rows.get(0).get("cv_path");
            if (cvPath == null || cvPath.isBlank()) return false;
            Path source = Paths.get(cvPath);
            if (!Files.isReadable(source)) {
                log.warn("CV du candidat {} absent du disque ({}) — non ajouté au profil {}", candidateId, cvPath, profileId);
                return false;
            }

            String original = (String) rows.get(0).get("cv_original_name");
            String name = original != null && !original.isBlank() ? original : "CV" + extensionOf(source.getFileName().toString());
            // Same folder as every other document of the profile: <storagePath>/<profileId>/.
            Path dir = Paths.get(storagePath, String.valueOf(profileId));
            Path target = dir.resolve("candidate-cv-" + candidateId + extensionOf(name));
            if (!Files.exists(target)) {
                Files.createDirectories(dir);
                Files.copy(source, target);
            }
            documentService.registerStagedDocument(profileId, target.toString(), name, DOCUMENT_TYPE, actorId);
            log.info("CV du candidat {} ajouté aux documents du profil {}", candidateId, profileId);
            return true;
        } catch (Exception e) {
            log.warn("CV du candidat {} non ajouté au profil {} : {}", candidateId, profileId, e.getMessage());
            return false;
        }
    }

    /** « .pdf » from « cv.PDF », empty when there is none. */
    static String extensionOf(String fileName) {
        if (fileName == null) return "";
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) return "";
        String ext = fileName.substring(dot).toLowerCase(java.util.Locale.ROOT);
        return ext.matches("\\.[a-z0-9]{1,5}") ? ext : "";
    }
}
