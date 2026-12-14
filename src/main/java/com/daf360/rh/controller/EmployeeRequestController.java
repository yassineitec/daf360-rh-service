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
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/hr/requests")
@RequiredArgsConstructor
public class EmployeeRequestController {

    private final EmployeeRequestService   requestService;
    private final com.daf360.rh.history.EmployeeRequestActivityService requestActivityService;
    private final DocumentGenerationService docService;

    /**
     * POST /api/hr/requests/{profileId}
     * Employee submits a new request. Validates no duplicate open request of same type.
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
     * GET /api/hr/requests?profileId=&status=&typeId=&paysId=&page=0&size=20
     */
    @GetMapping
    // Review RH-017: the RH desk (no profileId) = HR_UPDATE_PROFILE; one employee's requests =
    // that employee, or HR_UPDATE_PROFILE in its entities (checked in the service).
    @PreAuthorize("#profileId != null or hasAuthority('HR_UPDATE_PROFILE')")
    public ResponseEntity<PageResponse<RequestResponseDto>> list(
            @RequestParam(required = false) Long          profileId,
            @RequestParam(required = false) RequestStatus status,
            @RequestParam(required = false) Long          typeId,
            // Un ou plusieurs pays (drapeaux de la navbar) : paysId=179,64.
            @RequestParam(required = false) List<Long>    paysId,
            @PageableDefault(size = 20) Pageable          pageable,
            Authentication auth) {

        if (profileId != null) requestService.requireCanListFor(profileId, auth);
        RequestFilterDto filter = new RequestFilterDto();
        filter.setProfileId(profileId);
        filter.setStatus(status);
        filter.setTypeId(typeId);
        filter.setPaysIds(paysId);
        return ResponseEntity.ok(PageResponse.from(requestService.listRequests(filter, pageable)));
    }

    /**
     * GET /api/hr/requests/{id}
     */
    @GetMapping("/{id}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<RequestResponseDto> get(@PathVariable Long id, Authentication auth) {
        requestService.requireReadable(id, auth);   // review RH-019: requester or HR desk of its entity
        return ResponseEntity.ok(requestService.getById(id));
    }

    /** « Activité » panel of the request page — same reader rule as the request itself. */
    @GetMapping("/{id}/historique")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<java.util.List<com.daf360.rh.history.ProfileHistoryService.Entry>> activity(
            @PathVariable Long id, Authentication auth) {
        requestService.requireReadable(id, auth);   // review RH-019
        return ResponseEntity.ok(requestActivityService.getActivity(id));
    }

    /**
     * POST /api/hr/requests/{id}/process
     * HR Officer / Finance Officer processes (approve or reject).
     * Required: HR_MANAGER, ADMIN, or FINANCE_OFFICER
     */
    @PostMapping("/{id}/process")
    // Review RH-017: HR_ADMIN_ROLES no longer processes (no admin shortcut); the service adds the
    // country check and four-eyes (never one's own request).
    @PreAuthorize("hasAuthority('HR_UPDATE_PROFILE')")
    public ResponseEntity<RequestResponseDto> process(
            @PathVariable Long id,
            @Valid @RequestBody RequestProcessDto dto,
            Authentication auth) {
        return ResponseEntity.ok(requestService.processRequest(id, dto, auth));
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
        return ResponseEntity.ok(docService.listForRequest(id));
    }
}
