package com.daf360.rh.mission;

import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import java.util.UUID;

/**
 * Justificatifs des frais de mission, sur le disque du service :
 * {app.storage-path}/missions/{missionId}/{lineId}-{uuid}.{ext}. Le chemin RELATIF est stocké en base.
 * Remplaçable plus tard par SharePoint sans toucher aux appelants (décision 2026-12-16).
 * Même racine que {@code PendingPhotoStore} et les justificatifs d'absence.
 */
@Slf4j
@Component
public class MissionAttachmentStore {

    static final long MAX_BYTES = 10L * 1024 * 1024;
    static final Map<String, String> EXTENSIONS = Map.of(
            "application/pdf", "pdf", "image/jpeg", "jpg", "image/png", "png");

    @Value("${app.storage-path:./uploads/hr}")
    private String storagePath;

    public record Stored(String relativePath, String name, String contentType) {}
    public record Payload(byte[] bytes, String name, String contentType) {}

    public Stored save(Long missionId, Long lineId, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new AppException(ErrorCode.MISSION_ATTACHMENT_INVALID, "Aucun fichier reçu");
        }
        String contentType = file.getContentType() == null ? null : file.getContentType().split(";")[0].trim().toLowerCase();
        String ext = contentType == null ? null : EXTENSIONS.get(contentType);
        if (ext == null) {
            throw new AppException(ErrorCode.MISSION_ATTACHMENT_INVALID, "Justificatif : PDF, JPG ou PNG uniquement");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new AppException(ErrorCode.MISSION_ATTACHMENT_INVALID, "Justificatif : 10 Mo maximum");
        }
        String relative = "missions/" + missionId + "/" + lineId + "-" + UUID.randomUUID() + "." + ext;
        try {
            Path target = resolve(relative);
            Files.createDirectories(target.getParent());
            Files.write(target, file.getBytes());
        } catch (IOException e) {
            log.error("Mission {} line {}: receipt not stored: {}", missionId, lineId, e.getMessage());
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Justificatif non enregistré");
        }
        String name = file.getOriginalFilename();
        if (name == null || name.isBlank()) name = "justificatif." + ext;
        if (name.length() > 255) name = name.substring(name.length() - 255);
        return new Stored(relative, name, contentType);
    }

    public Payload read(String relativePath, String name, String contentType) {
        try {
            return new Payload(Files.readAllBytes(resolve(relativePath)), name, contentType);
        } catch (IOException e) {
            throw new AppException(ErrorCode.MISSION_ATTACHMENT_INVALID, "Justificatif introuvable sur le serveur");
        }
    }

    public void delete(String relativePath) {
        if (relativePath == null) return;
        try {
            Files.deleteIfExists(resolve(relativePath));
        } catch (IOException | AppException e) {
            log.warn("Mission receipt {} not deleted: {}", relativePath, e.getMessage());
        }
    }

    private Path root() { return Paths.get(storagePath).toAbsolutePath().normalize(); }

    /** Refuse tout chemin qui sortirait de la racine (« ../ »). */
    private Path resolve(String relativePath) {
        Path p = root().resolve(relativePath).normalize();
        if (!p.startsWith(root())) throw new AppException(ErrorCode.FORBIDDEN, "Chemin de justificatif invalide");
        return p;
    }
}
