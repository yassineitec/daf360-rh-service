package com.daf360.rh.internship;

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
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Pièces des dossiers stagiaires, sur le disque du service (design décision 5 — SharePoint plus tard) :
 * {app.storage-path}/interns/{internId}/{uuid}.{ext}. Le chemin RELATIF est stocké en base.
 * Formats PDF, JPG, PNG, DOC, DOCX ; 10 Mo maximum ; la signature du contenu doit correspondre à
 * l'extension (le type annoncé par le navigateur n'est pas fiable, surtout pour .doc/.docx).
 *
 * Même structure que MissionAttachmentStore : une suppression n'a lieu qu'APRÈS le commit, et un
 * fichier écrit pendant une transaction annulée est retiré. Hors transaction, tout est immédiat.
 */
@Slf4j
@Component
public class InternDocumentStore {

    static final long MAX_BYTES = 10L * 1024 * 1024;
    /** extension → content type stocké. */
    static final Map<String, String> TYPES = Map.of(
            "pdf",  "application/pdf",
            "jpg",  "image/jpeg",
            "jpeg", "image/jpeg",
            "png",  "image/png",
            "doc",  "application/msword",
            "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");

    @Value("${app.storage-path:./uploads/hr}")
    private String storagePath;

    public record Stored(String relativePath, String name, String contentType, long size) {}
    public record Payload(byte[] bytes, String name, String contentType) {}

    public Stored save(Long internId, MultipartFile file) {
        if (file == null || file.isEmpty()) throw invalid("Aucun fichier reçu");
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().trim();
        name = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);   // sans chemin client
        int dot = name.lastIndexOf('.');
        String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        String type = TYPES.get(ext);
        if (type == null) throw invalid("Formats acceptés : PDF, JPG, PNG, DOC, DOCX");
        if (file.getSize() > MAX_BYTES) throw invalid("Document : 10 Mo maximum");
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw invalid("Document illisible");
        }
        if (!contentMatches(ext, bytes)) {
            throw invalid("Le contenu du fichier ne correspond pas à son type (" + ext.toUpperCase(Locale.ROOT) + " attendu)");
        }
        String relative = "interns/" + internId + "/" + UUID.randomUUID() + "." + ("jpeg".equals(ext) ? "jpg" : ext);
        Path target = resolve(relative);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, bytes);
        } catch (IOException e) {
            log.error("Intern {}: document not stored: {}", internId, e.getMessage());
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Document non enregistré");
        }
        removeIfRolledBack(target);
        if (name.length() > 255) name = name.substring(name.length() - 255);
        return new Stored(relative, name, type, bytes.length);
    }

    public Payload read(String relativePath, String name, String contentType) {
        try {
            return new Payload(Files.readAllBytes(resolve(relativePath)), name, contentType);
        } catch (NoSuchFileException e) {
            throw new AppException(ErrorCode.INTERN_DOCUMENT_NOT_FOUND, "Document introuvable sur le serveur");
        } catch (IOException e) {
            log.error("Intern document {} unreadable: {}", relativePath, e.getMessage());
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Document illisible");
        }
    }

    /** Remet sur le disque un fichier récupéré de SharePoint (cache local), sans jamais échouer. */
    public void restore(String relativePath, byte[] bytes) {
        if (relativePath == null || bytes == null) return;
        try {
            Path target = resolve(relativePath);
            Files.createDirectories(target.getParent());
            Files.write(target, bytes);
        } catch (Exception e) {
            log.warn("Intern document {} not re-cached: {}", relativePath, e.getMessage());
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
            log.warn("Intern document {} not deleted: {}", relativePath, e.getMessage());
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
                    log.warn("Orphan intern document {} not removed: {}", written, e.getMessage());
                }
            }
        });
    }

    /** Magic bytes: the file must really be what its extension says. */
    static boolean contentMatches(String ext, byte[] b) {
        return switch (ext) {
            case "pdf" -> startsWith(b, 0x25, 0x50, 0x44, 0x46);                          // %PDF
            case "png" -> startsWith(b, 0x89, 0x50, 0x4E, 0x47);                          // .PNG
            case "jpg", "jpeg" -> startsWith(b, 0xFF, 0xD8, 0xFF);
            case "doc" -> startsWith(b, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1);  // OLE2
            case "docx" -> startsWith(b, 0x50, 0x4B, 0x03, 0x04) && isWordPackage(b);   // ZIP + word/
            default -> false;
        };
    }

    /** Max entries read before giving up — a real .docx has a few dozen. */
    static final int MAX_ZIP_ENTRIES = 2000;

    /**
     * A .docx is an OOXML zip: it must contain a {@code word/} part (word/document.xml…). Any other zip
     * renamed .docx (archive, .xlsx, .pptx…) is refused. Entry names only; nothing is extracted.
     */
    static boolean isWordPackage(byte[] b) {
        try (java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(b))) {
            java.util.zip.ZipEntry e;
            int n = 0;
            while ((e = zip.getNextEntry()) != null && n++ < MAX_ZIP_ENTRIES) {
                if (e.getName().startsWith("word/")) return true;
            }
            return false;
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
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
        if (!p.startsWith(root())) throw new AppException(ErrorCode.FORBIDDEN, "Chemin de document invalide");
        return p;
    }

    private static AppException invalid(String message) { return new AppException(ErrorCode.INTERN_DOCUMENT_INVALID, message); }
}
