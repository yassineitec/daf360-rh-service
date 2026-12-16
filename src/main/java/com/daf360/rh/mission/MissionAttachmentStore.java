package com.daf360.rh.mission;

import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import java.util.UUID;

/**
 * Justificatifs des frais de mission, sur le disque du service :
 * {app.storage-path}/missions/{missionId}/{lineId}-{uuid}.{ext}. Le chemin RELATIF est stocké en base.
 * Remplaçable plus tard par SharePoint sans toucher aux appelants (décision 2026-12-16).
 * Même racine que {@code PendingPhotoStore} et les justificatifs d'absence.
 *
 * Le disque suit la transaction : une suppression n'a lieu qu'APRÈS le commit (un rollback garde
 * le fichier que la base référence encore), et un fichier écrit pendant une transaction annulée
 * est retiré. Hors transaction, tout est immédiat.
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
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new AppException(ErrorCode.MISSION_ATTACHMENT_INVALID, "Justificatif illisible");
        }
        if (!contentMatches(ext, bytes)) {
            throw new AppException(ErrorCode.MISSION_ATTACHMENT_INVALID,
                    "Le contenu du fichier ne correspond pas à son type (PDF, JPG ou PNG attendu)");
        }
        String relative = "missions/" + missionId + "/" + lineId + "-" + UUID.randomUUID() + "." + ext;
        Path target = resolve(relative);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, bytes);
        } catch (IOException e) {
            log.error("Mission {} line {}: receipt not stored: {}", missionId, lineId, e.getMessage());
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Justificatif non enregistré");
        }
        removeIfRolledBack(target);
        String name = file.getOriginalFilename();
        if (name == null || name.isBlank()) name = "justificatif." + ext;
        if (name.length() > 255) name = name.substring(name.length() - 255);
        return new Stored(relative, name, contentType);
    }

    public Payload read(String relativePath, String name, String contentType) {
        try {
            return new Payload(Files.readAllBytes(resolve(relativePath)), name, contentType);
        } catch (NoSuchFileException e) {
            throw new AppException(ErrorCode.MISSION_ATTACHMENT_NOT_FOUND, "Justificatif introuvable sur le serveur");
        } catch (IOException e) {
            log.error("Mission receipt {} unreadable: {}", relativePath, e.getMessage());
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Justificatif illisible");
        }
    }

    /** Deletes the file — after the commit when a transaction is active, immediately otherwise. */
    public void delete(String relativePath) {
        if (relativePath == null) return;
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { deleteNow(relativePath); }
            });
        } else {
            deleteNow(relativePath);
        }
    }

    private void deleteNow(String relativePath) {
        try {
            Files.deleteIfExists(resolve(relativePath));
        } catch (IOException | AppException e) {
            log.warn("Mission receipt {} not deleted: {}", relativePath, e.getMessage());
        }
    }

    /** A file written inside a transaction that rolls back is referenced by nothing: remove it. */
    private void removeIfRolledBack(Path written) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status != STATUS_ROLLED_BACK) return;
                try {
                    Files.deleteIfExists(written);
                } catch (IOException e) {
                    log.warn("Orphan mission receipt {} not removed: {}", written, e.getMessage());
                }
            }
        });
    }

    /** Magic bytes: the declared type must be what the file really is. */
    static boolean contentMatches(String ext, byte[] b) {
        return switch (ext) {
            case "pdf" -> startsWith(b, 0x25, 0x50, 0x44, 0x46);              // %PDF
            case "png" -> startsWith(b, 0x89, 0x50, 0x4E, 0x47);              // .PNG
            case "jpg" -> startsWith(b, 0xFF, 0xD8, 0xFF);
            default -> false;
        };
    }

    private static boolean startsWith(byte[] b, int... prefix) {
        if (b == null || b.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) {
            if ((b[i] & 0xFF) != prefix[i]) return false;
        }
        return true;
    }

    private Path root() { return Paths.get(storagePath).toAbsolutePath().normalize(); }

    /** Refuse tout chemin qui sortirait de la racine (« ../ »). */
    private Path resolve(String relativePath) {
        Path p = root().resolve(relativePath).normalize();
        if (!p.startsWith(root())) throw new AppException(ErrorCode.FORBIDDEN, "Chemin de justificatif invalide");
        return p;
    }
}
