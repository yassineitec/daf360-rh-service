package com.daf360.rh.service.photo;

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
import java.util.Optional;
import java.util.UUID;

/**
 * The photo an employee proposes through a « Mise à jour photo de profil » request
 * (CHANGEMENT_PHOTO, 2026-12-14). It waits in {storagePath}/{profileId}/pending-photo-*.ext
 * until the request is decided: approved → it becomes the profile photo
 * (EmployeeProfileService.applyApprovedPhoto); rejected or cancelled → deleted.
 *
 * The request carries it as attachment_url = "pending-photo:{file name}" — a name, never a path,
 * so the stored value cannot point outside the employee's folder.
 */
@Slf4j
@Component
public class PendingPhotoStore {

    public static final String PREFIX = "pending-photo:";
    private static final long MAX_BYTES = 3L * 1024 * 1024;

    @Value("${app.storage-path:./uploads/hr}")
    private String storagePath;

    public record Photo(byte[] bytes, String contentType, String ext) {}

    /** Same rules as the direct upload: JPEG / PNG / WebP, 3 Mo. Returns the attachment value. */
    public String save(Long profileId, MultipartFile file) {
        String type = file == null ? null : file.getContentType();
        if (type == null || !(type.startsWith("image/jpeg") || type.startsWith("image/png") || type.startsWith("image/webp"))) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Type de fichier non supporté. Formats acceptés : JPEG, PNG, WebP.");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION, "Photo trop volumineuse. Taille maximale : 3 Mo.");
        }
        String ext = type.contains("png") ? ".png" : type.contains("webp") ? ".webp" : ".jpg";
        String name = "pending-photo-" + UUID.randomUUID() + ext;
        try {
            Path dir = folder(profileId);
            Files.createDirectories(dir);
            Files.write(dir.resolve(name), file.getBytes());
        } catch (IOException e) {
            log.error("Pending photo of profile {} could not be stored: {}", profileId, e.getMessage());
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION, "Erreur lors du téléversement de la photo.");
        }
        return PREFIX + name;
    }

    public static boolean isPendingPhoto(String attachmentUrl) {
        return attachmentUrl != null && attachmentUrl.startsWith(PREFIX);
    }

    public Optional<Photo> read(Long profileId, String attachmentUrl) {
        Path file = resolve(profileId, attachmentUrl);
        if (file == null || !Files.isRegularFile(file)) return Optional.empty();
        try {
            String name = file.getFileName().toString();
            String ext = name.substring(name.lastIndexOf('.'));
            String type = ".png".equals(ext) ? "image/png" : ".webp".equals(ext) ? "image/webp" : "image/jpeg";
            return Optional.of(new Photo(Files.readAllBytes(file), type, ext));
        } catch (IOException e) {
            log.warn("Pending photo {} unreadable: {}", file, e.getMessage());
            return Optional.empty();
        }
    }

    public void delete(Long profileId, String attachmentUrl) {
        Path file = resolve(profileId, attachmentUrl);
        if (file == null) return;
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("Pending photo {} not deleted: {}", file, e.getMessage());
        }
    }

    private Path folder(Long profileId) {
        return Paths.get(storagePath, String.valueOf(profileId)).toAbsolutePath().normalize();
    }

    /** The file inside the employee's folder — null for anything else. */
    private Path resolve(Long profileId, String attachmentUrl) {
        if (!isPendingPhoto(attachmentUrl)) return null;
        String name = attachmentUrl.substring(PREFIX.length());
        if (!name.matches("pending-photo-[0-9a-fA-F-]{36}\\.(jpg|png|webp)")) return null;
        Path dir = folder(profileId);
        Path file = dir.resolve(name).normalize();
        return file.startsWith(dir) ? file : null;
    }
}
