package com.daf360.rh.controller;

import com.daf360.rh.common.PageResponse;
import com.daf360.rh.domain.enums.RequestStatus;
import com.daf360.rh.dto.requests.*;
import com.daf360.rh.service.DocumentGenerationService;
import com.daf360.rh.service.EmployeeRequestService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequestMapping("/api/hr/requests")
@RequiredArgsConstructor
public class EmployeeRequestController {

    /** Either step; the service checks which one the request is at. */
    private static final String DECIDE = "hasAnyAuthority('HR_UPDATE_PROFILE', 'RH_APPROVE_SENSITIVE_REQUESTS')";

    private final EmployeeRequestService   requestService;
    private final com.daf360.rh.history.EmployeeRequestActivityService requestActivityService;
    private final DocumentGenerationService docService;

    /**
     * POST /api/hr/requests/{profileId}
     * Employee submits a new request — for their own profile only (checked in the service).
     * Validates no duplicate open request of same type.
     */
    @PostMapping("/{profileId}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<RequestResponseDto> submit(
            @PathVariable Long profileId,
            @Valid @RequestBody RequestSubmitDto dto,
            Authentication auth) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(requestService.submitRequest(profileId, dto, auth));
    }

    /**
     * GET /api/hr/requests?profileId=&status=&typeId=&paysId=&open=&page=0&size=20
     * typeId peut être répété (panneau Filtres, choix multiple) : typeId=3&typeId=7.
     */
    @GetMapping
    // Review RH-017: the RH desk (no profileId) = HR_UPDATE_PROFILE; one employee's requests =
    // that employee, or HR_UPDATE_PROFILE in its entities (checked in the service).
    // RH_APPROVE_SENSITIVE_REQUESTS alone lists the two-approval requests only (service).
    @PreAuthorize("#profileId != null or hasAnyAuthority('HR_UPDATE_PROFILE', 'RH_APPROVE_SENSITIVE_REQUESTS')")
    public ResponseEntity<PageResponse<RequestResponseDto>> list(
            @RequestParam(required = false) Long          profileId,
            @RequestParam(required = false) RequestStatus status,
            // Un ou plusieurs pays (drapeaux de la navbar) : paysId=179,64.
            @RequestParam(required = false) List<Long>    paysId,
            // Undecided requests only: the inbox, which must not lose one behind a page of decided ones.
            @RequestParam(defaultValue = "false") boolean open,
            @ModelAttribute RequestPanelParams panel,
            @PageableDefault(size = 20) Pageable          pageable,
            Authentication auth,
            // typeId : une ou plusieurs valeurs (paramètres répétés, voir typeIds()).
            jakarta.servlet.http.HttpServletRequest request) {

        if (profileId != null) requestService.requireCanListFor(profileId, auth);
        RequestFilterDto filter = panel.toFilter(status, typeIds(request), paysId, open);
        filter.setProfileId(profileId);
        return ResponseEntity.ok(PageResponse.from(requestService.listRequests(filter, pageable, auth)));
    }

    /**
     * GET /api/hr/requests/counts — cartes KPI des écrans RH (/rh/requests, historique) sur
     * TOUTES les demandes filtrées : total, nombre par statut, et urgence SLA des demandes en
     * cours (critical / warning / ok). Mêmes filtres que la liste RH (sans profileId).
     */
    @GetMapping("/counts")
    @PreAuthorize("hasAnyAuthority('HR_UPDATE_PROFILE', 'RH_APPROVE_SENSITIVE_REQUESTS')")
    public ResponseEntity<java.util.Map<String, Long>> counts(
            @RequestParam(required = false) RequestStatus status,
            @RequestParam(required = false) List<Long>    paysId,
            @RequestParam(defaultValue = "false") boolean open,
            @ModelAttribute RequestPanelParams panel,
            Authentication auth,
            jakarta.servlet.http.HttpServletRequest request) {
        return ResponseEntity.ok(requestService.countRequests(panel.toFilter(status, typeIds(request), paysId, open), auth));
    }

    /**
     * Les types demandés : typeId répété (typeId=3&typeId=7), une seule valeur pour les anciens
     * appelants. Lu à la main : un {@code List<Long>} de Spring découperait aussi sur les virgules.
     * Une valeur non numérique répond 400, comme l'ancien {@code @RequestParam Long typeId}.
     */
    private static List<Long> typeIds(jakarta.servlet.http.HttpServletRequest request) {
        String[] values = request.getParameterValues("typeId");
        if (values == null) return List.of();
        List<Long> ids = new java.util.ArrayList<>();
        for (String v : values) {
            if (v == null || v.isBlank()) continue;
            try {
                ids.add(Long.valueOf(v.trim()));
            } catch (NumberFormatException e) {
                throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, "typeId invalide : " + v);
            }
        }
        return ids;
    }

    /**
     * Recherche et panneau Filtres des écrans RH, appliqués par le serveur avant la pagination.
     * Les bornes de dates sont des instants (minuit LOCAL de l'écran) : début inclus, fin exclue.
     */
    @lombok.Data
    public static class RequestPanelParams {
        /** Décidées seulement (APPROVED / REJECTED / CANCELLED). */
        private boolean decided;
        /** Plusieurs statuts : statuses=APPROVED&statuses=REJECTED (ou séparés par des virgules). */
        private List<RequestStatus> statuses;
        /** Nom du collaborateur. */
        private String search;
        /** critical / warning / ok. */
        private String urgency;
        @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME)
        private java.time.OffsetDateTime submittedFrom;
        @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME)
        private java.time.OffsetDateTime submittedBefore;
        @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME)
        private java.time.OffsetDateTime decidedFrom;
        @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME)
        private java.time.OffsetDateTime decidedBefore;

        RequestFilterDto toFilter(RequestStatus status, List<Long> typeIds, List<Long> paysId, boolean open) {
            RequestFilterDto f = new RequestFilterDto();
            f.setStatus(status);
            f.setTypeIds(typeIds);
            f.setPaysIds(paysId);
            f.setOpen(open);
            f.setDecided(decided);
            f.setStatuses(statuses);
            f.setSearch(search);
            f.setUrgency(urgency);
            f.setSubmittedFrom(submittedFrom);
            f.setSubmittedBefore(submittedBefore);
            f.setDecidedFrom(decidedFrom);
            f.setDecidedBefore(decidedBefore);
            return f;
        }
    }

    /**
     * GET /api/hr/requests/{id}
     */
    @GetMapping("/{id}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<RequestResponseDto> get(@PathVariable Long id, Authentication auth) {
        requestService.requireReadable(id, auth);   // review RH-019: requester or HR desk of its entity
        return ResponseEntity.ok(requestService.getById(id, auth));
    }

    /** « Activité » panel of the request page — same reader rule as the request itself. */
    @GetMapping("/{id}/historique")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<java.util.List<com.daf360.rh.history.ProfileHistoryService.Entry>> activity(
            @PathVariable Long id, Authentication auth) {
        requestService.requireReadable(id, auth);   // review RH-019
        return ResponseEntity.ok(requestActivityService.getActivity(id, auth));
    }

    /**
     * POST /api/hr/requests/{id}/take-charge — « Prendre en charge »: the caller becomes the
     * officer and the request moves to IN_REVIEW. Also takes over a colleague's request.
     */
    @PostMapping("/{id}/take-charge")
    @PreAuthorize("hasAuthority('HR_UPDATE_PROFILE')")
    public ResponseEntity<RequestResponseDto> takeCharge(@PathVariable Long id, Authentication auth) {
        return ResponseEntity.ok(requestService.takeCharge(id, auth));
    }

    /**
     * POST /api/hr/requests/{id}/process — accept (does the work and closes) or refuse.
     * Review RH-017: HR_ADMIN_ROLES no longer processes (no admin shortcut). The service checks
     * the country, four-eyes, and the code of the step: HR_UPDATE_PROFILE for the first decision,
     * RH_APPROVE_SENSITIVE_REQUESTS for the second approval.
     */
    @PostMapping(value = "/{id}/process", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize(DECIDE)
    public ResponseEntity<RequestResponseDto> process(
            @PathVariable Long id,
            @Valid @RequestBody RequestProcessDto dto,
            Authentication auth) {
        return ResponseEntity.ok(requestService.processRequest(id, dto, null, auth));
    }

    /** Same, with the PDF handed to the employee: part « decision » (JSON) + part « file ». */
    @PostMapping(value = "/{id}/process", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize(DECIDE)
    public ResponseEntity<RequestResponseDto> processWithFile(
            @PathVariable Long id,
            @Valid @RequestPart("decision") RequestProcessDto dto,
            @RequestPart("file") MultipartFile file,
            Authentication auth) {
        return ResponseEntity.ok(requestService.processRequest(id, dto, file, auth));
    }

    /** GET /api/hr/requests/{id}/document/preview?lang=fr — the PDF before accepting; saves nothing. */
    @GetMapping("/{id}/document/preview")
    @PreAuthorize("hasAuthority('HR_UPDATE_PROFILE')")
    public ResponseEntity<byte[]> previewDocument(@PathVariable Long id,
                                                  @RequestParam(defaultValue = "fr") String lang,
                                                  Authentication auth) {
        return pdf(requestService.previewDocument(id, lang, auth), "apercu-demande-" + id);
    }

    /** GET /api/hr/requests/{id}/document/{documentId}/file — HR, or the employee once accepted. */
    @GetMapping("/{id}/document/{documentId}/file")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<byte[]> documentFile(@PathVariable Long id, @PathVariable Long documentId,
                                               Authentication auth) {
        return pdf(requestService.documentFile(id, documentId, auth), "document-" + documentId);
    }

    private static ResponseEntity<byte[]> pdf(byte[] bytes, String name) {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + name + ".pdf\"")
                .body(bytes);
    }

    /**
     * POST /api/hr/requests/{id}/cancel
     * Employee cancels their own SUBMITTED request. Review RH-017: the owner is the caller (token);
     * the old ?profileId= is still accepted and ignored, so existing clients keep working.
     */
    @PostMapping("/{id}/cancel")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<RequestResponseDto> cancel(
            @PathVariable Long id,
            @RequestParam(required = false) Long profileId,
            Authentication auth) {
        return ResponseEntity.ok(requestService.cancelRequest(id, auth));
    }

    /**
     * GET /api/hr/requests/{id}/document
     * Returns generated documents for an approved DOCUMENT-category request.
     */
    @GetMapping("/{id}/document")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<List<GeneratedDocumentResponseDto>> getDocuments(@PathVariable Long id, Authentication auth) {
        requestService.requireReadable(id, auth);   // review RH-019 (the shell's « Mes documents » reads its own)
        return ResponseEntity.ok(requestService.documentsVisible(id, auth) ? docService.listForRequest(id) : List.of());
    }
}
