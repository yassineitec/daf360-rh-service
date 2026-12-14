package com.daf360.rh.controller;

import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.domain.EmployeeRequest;
import com.daf360.rh.domain.RequestTypeCatalog;
import com.daf360.rh.dto.requests.RequestResponseDto;
import com.daf360.rh.dto.requests.RequestSubmitDto;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.repository.EmployeeProfileRepository;
import com.daf360.rh.repository.EmployeeRequestRepository;
import com.daf360.rh.repository.RequestTypeCatalogRepository;
import com.daf360.rh.security.ProfileAccess;
import com.daf360.rh.service.EmployeeRequestService;
import com.daf360.rh.service.photo.PendingPhotoStore;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;

/**
 * « Mise à jour photo de profil » (CHANGEMENT_PHOTO, 2026-12-14). The employee no longer
 * replaces their photo directly (ProfileAccess.canUpdatePhoto): « Mon profil » sends the new
 * picture here, which files the request; RH sees the picture on the request and decides.
 * Approved → it becomes the profile photo; rejected / cancelled → deleted
 * (EmployeeRequestService, PendingPhotoStore).
 */
@RestController
@RequiredArgsConstructor
public class PhotoChangeRequestController {

    private static final String TYPE_CODE = "CHANGEMENT_PHOTO";
    /** Same codes as POST /requests/{id}/process — who decides may see the picture. */
    private static final Set<String> DECIDERS = Set.of("HR_UPDATE_PROFILE", "HR_ADMIN_ROLES");

    private final EmployeeRequestService       requestService;
    private final EmployeeRequestRepository    requestRepo;
    private final RequestTypeCatalogRepository typeRepo;
    private final EmployeeProfileRepository    profileRepo;
    private final PendingPhotoStore            pendingPhotos;
    private final ProfileAccess                profileAccess;
    private final JdbcTemplate                 jdbc;

    /** The open photo request of a profile, for the « en attente » label of Mon profil. */
    public record PendingPhotoRequest(Long requestId, String status, OffsetDateTime submissionDate) {}

    /** POST — the employee's new photo (+ optional comment) → a CHANGEMENT_PHOTO request. */
    @PostMapping(value = "/api/hr/profiles/{profileId}/photo-request", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("@profileAccess.isOwnProfile(#profileId, authentication)")
    public ResponseEntity<RequestResponseDto> submit(@PathVariable Long profileId,
                                                     @RequestParam("file") MultipartFile file,
                                                     @RequestParam(value = "comment", required = false) String comment,
                                                     Authentication auth) {
        EmployeeProfile profile = profileRepo.findById(profileId).orElseThrow(() ->
                new AppException(ErrorCode.EMPLOYEE_NOT_FOUND, "Profil introuvable: id=" + profileId));
        RequestTypeCatalog type = typeRepo.findByPaysIdAndTypeCode(profile.getPaysId(), TYPE_CODE)
                .filter(t -> Boolean.TRUE.equals(t.getIsActive()))
                .orElseThrow(() -> new AppException(ErrorCode.REQUEST_TYPE_NOT_FOUND,
                        "La demande de changement de photo n'est pas disponible pour votre pays."));

        String attachment = pendingPhotos.save(profileId, file);
        RequestSubmitDto dto = new RequestSubmitDto();
        dto.setTypeId(type.getId());
        dto.setAttachmentUrl(attachment);
        dto.setComment(comment == null || comment.isBlank() ? null
                : comment.length() > 500 ? comment.substring(0, 500) : comment.trim());
        try {
            return ResponseEntity.status(HttpStatus.CREATED).body(requestService.submitRequest(profileId, dto, auth));
        } catch (RuntimeException e) {
            pendingPhotos.delete(profileId, attachment); // e.g. a photo request already open
            throw e;
        }
    }

    /** GET — the profile's open photo request, 204 when there is none. */
    @GetMapping("/api/hr/profiles/{profileId}/photo-request")
    @PreAuthorize("@profileAccess.canReadProfile(#profileId, authentication)")
    public ResponseEntity<PendingPhotoRequest> pending(@PathVariable Long profileId) {
        List<PendingPhotoRequest> rows = jdbc.query("""
                SELECT TOP 1 r.id, r.status, r.submission_date
                FROM dbo.employee_requests r
                JOIN dbo.request_type_catalog t ON t.id = r.request_type_id
                WHERE r.employee_profile_id = ? AND t.type_code = ?
                  AND r.status IN ('SUBMITTED', 'IN_REVIEW', 'PENDING_L2')
                ORDER BY r.submission_date DESC""",
                (rs, i) -> new PendingPhotoRequest(rs.getLong("id"), rs.getString("status"),
                        rs.getObject("submission_date", OffsetDateTime.class)),
                profileId, TYPE_CODE);
        return rows.isEmpty() ? ResponseEntity.noContent().build() : ResponseEntity.ok(rows.get(0));
    }

    /** GET — the proposed picture of a request: its author, or whoever may decide it. */
    @GetMapping("/api/hr/requests/{requestId}/pending-photo")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<byte[]> photo(@PathVariable Long requestId, Authentication auth) {
        EmployeeRequest r = requestRepo.findById(requestId).orElseThrow(() ->
                new AppException(ErrorCode.REQUEST_NOT_FOUND, "Demande introuvable: id=" + requestId));
        boolean decider = auth.getAuthorities().stream().anyMatch(a -> DECIDERS.contains(a.getAuthority()));
        if (!decider && !profileAccess.isOwnProfile(r.getEmployeeProfileId(), auth)) {
            throw new AppException(ErrorCode.FORBIDDEN, "Accès refusé à cette photo.");
        }
        return pendingPhotos.read(r.getEmployeeProfileId(), r.getAttachmentUrl())
                .map(p -> ResponseEntity.ok()
                        .contentType(MediaType.parseMediaType(p.contentType()))
                        .cacheControl(CacheControl.noStore())
                        .body(p.bytes()))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
