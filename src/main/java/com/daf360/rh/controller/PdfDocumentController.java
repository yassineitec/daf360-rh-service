package com.daf360.rh.controller;

import com.daf360.rh.dto.pdf.GeneratedDocumentResponse;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.service.pdf.PdfDocumentService;
import com.daf360.rh.service.pdf.PdfGenerationException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/hr/documents")
@RequiredArgsConstructor
public class PdfDocumentController {

    private final PdfDocumentService pdfService;

    /**
     * The two attestations that print the salary (review RH-002): HR_UPDATE_PROFILE plus a
     * Rémunération read code — except when generated for an employee's own approved request
     * (a requestId is sent from « Demandes RH »), which stays on HR_UPDATE_PROFILE until that
     * page is reviewed (RH-019).
     */
    private static final String SALARY_DOC_AUTH =
            "hasAuthority('HR_UPDATE_PROFILE') and ("
            + "hasAnyAuthority('PAYROLL_VIEW_EMPLOYEE_CONFIG', 'PAYROLL_MANAGE_EMPLOYEE_CONFIG')"
            + " or #body['requestId'] != null)";

    // -------------------------------------------------------------------------
    // Functional interface for uniform error handling
    // -------------------------------------------------------------------------

    @FunctionalInterface
    private interface PdfSupplier {
        GeneratedDocumentResponse get();
    }

    private ResponseEntity<Object> generateAndReturn(PdfSupplier supplier) {
        try {
            return ResponseEntity.ok(supplier.get());
        } catch (AppException e) {
            log.warn("PDF generation business rule violation: {}", e.getMessage());
            return ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT)
                    .body(Map.of("error", e.getMessage()));
        } catch (PdfGenerationException e) {
            log.error("PDF service error: {}", e.getMessage());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", e.getMessage()));
        }
    }

    // -------------------------------------------------------------------------
    // Endpoints
    // -------------------------------------------------------------------------

    @PostMapping("/decharge-responsabilite")
    @PreAuthorize("hasAnyAuthority('IT_PROVISIONING', 'HR_ONBOARDING')")
    public ResponseEntity<Object> generateDecharge(
            @RequestBody Map<String, Object> body,
            Authentication auth) {
        Long candidateId       = toLong(body.get("candidateId"));
        Long itProvisioningId  = toLong(body.get("itProvisioningId"));
        String context         = (String) body.get("context");
        Long actorId           = actorId(auth);
        return generateAndReturn(() ->
                pdfService.generateDechargePdf(candidateId, itProvisioningId, context, actorId));
    }

    @PostMapping("/attestation-travail")
    @PreAuthorize("hasAnyAuthority('HR_UPDATE_PROFILE', 'HR_ONBOARDING')")
    public ResponseEntity<Object> generateAttestationTravail(
            @RequestBody Map<String, Object> body,
            Authentication auth) {
        Long employeeProfileId = toLong(body.get("employeeProfileId"));
        Long requestId         = toLong(body.get("requestId"));
        Long actorId           = actorId(auth);
        String lang            = lang(body);
        return generateAndReturn(() ->
                pdfService.generateAttestationTravailPdf(employeeProfileId, requestId, actorId, lang));
    }

    @PostMapping("/attestation-salaire")
    @PreAuthorize(SALARY_DOC_AUTH)
    public ResponseEntity<Object> generateAttestationSalaire(
            @RequestBody Map<String, Object> body,
            Authentication auth) {
        Long employeeProfileId = toLong(body.get("employeeProfileId"));
        Long requestId         = toLong(body.get("requestId"));
        Long actorId           = actorId(auth);
        String lang            = lang(body);
        return generateAndReturn(() ->
                pdfService.generateAttestationSalairePdf(employeeProfileId, requestId, actorId, lang));
    }

    @PostMapping("/attestation-non-benefice-pret")
    @PreAuthorize("hasAnyAuthority('HR_UPDATE_PROFILE')")
    public ResponseEntity<Object> generateAttestationNonBeneficePret(
            @RequestBody Map<String, Object> body,
            Authentication auth) {
        Long employeeProfileId = toLong(body.get("employeeProfileId"));
        Long requestId         = toLong(body.get("requestId"));
        Long actorId           = actorId(auth);
        String lang            = lang(body);
        return generateAndReturn(() ->
                pdfService.generateAttestationNonBeneficePretPdf(employeeProfileId, requestId, actorId, lang));
    }

    @PostMapping("/attestation-titularisation")
    @PreAuthorize("hasAnyAuthority('HR_UPDATE_PROFILE')")
    public ResponseEntity<Object> generateAttestationTitularisation(
            @RequestBody Map<String, Object> body,
            Authentication auth) {
        Long employeeProfileId = toLong(body.get("employeeProfileId"));
        Long requestId         = toLong(body.get("requestId"));
        Long actorId           = actorId(auth);
        String lang            = lang(body);
        return generateAndReturn(() ->
                pdfService.generateAttestationTitularisationPdf(employeeProfileId, requestId, actorId, lang));
    }

    @PostMapping("/attestation-domiciliation-salaire")
    @PreAuthorize(SALARY_DOC_AUTH)
    public ResponseEntity<Object> generateAttestationDomiciliationSalaire(
            @RequestBody Map<String, Object> body,
            Authentication auth) {
        Long employeeProfileId = toLong(body.get("employeeProfileId"));
        Long requestId         = toLong(body.get("requestId"));
        Long actorId           = actorId(auth);
        String lang            = lang(body);
        return generateAndReturn(() ->
                pdfService.generateAttestationDomiciliationSalairePdf(employeeProfileId, requestId, actorId, lang));
    }

    @PostMapping("/lettre-invitation-arx-france")
    //@PreAuthorize("hasAnyAuthority('HR_UPDATE_PROFILE')")
    public ResponseEntity<Object> generateLettreInvitation(
            @RequestBody Map<String, Object> body,
            Authentication auth) {
        Long employeeProfileId = toLong(body.get("employeeProfileId"));
        Long requestId         = toLong(body.get("requestId"));
        Long actorId           = actorId(auth);
        String lang            = lang(body);

        Map<String, Object> extra = new HashMap<>();
        for (String field : new String[]{
                "passportNumber", "birthDate", "birthCity",
                "senderName", "senderTitle", "senderAddress", "senderCity",
                "tripStartDate", "tripEndDate", "hotel"}) {
            if (body.get(field) != null) extra.put(field, body.get(field));
        }

        return generateAndReturn(() ->
                pdfService.generateLettreInvitationPdf(employeeProfileId, requestId, actorId, extra, lang));
    }

    @GetMapping("/by-request/{requestId}")
    @PreAuthorize("hasAnyAuthority('HR_UPDATE_PROFILE', 'HR_ONBOARDING')")
    public ResponseEntity<GeneratedDocumentResponse> getByRequest(@PathVariable Long requestId) {
        return pdfService.findByRequest(requestId)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    // Listed in the profile's Documents tab, so same rule as that tab.
    @GetMapping("/by-profile/{profileId}")
    @PreAuthorize("@profileAccess.canReadDocuments(#profileId, authentication)")
    public ResponseEntity<List<GeneratedDocumentResponse>> getByProfile(@PathVariable Long profileId) {
        return ResponseEntity.ok(pdfService.listByProfile(profileId));
    }

    @GetMapping("/download/{id}")
    @PreAuthorize("hasAnyAuthority('HR_UPDATE_PROFILE', 'HR_ONBOARDING', 'RH_VIEW_EMPLOYEE_DOCUMENTS', "
            + "'HR_CREATE_PROFILE', 'HR_ARCHIVE_PROFILE', 'HR_ADMIN_ROLES', 'ADMIN_ROLES')")
    public ResponseEntity<byte[]> download(@PathVariable Long id) {
        try {
            byte[] bytes = pdfService.downloadDocument(id);
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_PDF)
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "inline; filename=\"document-" + id + ".pdf\"")
                    .body(bytes);
        } catch (AppException e) {
            return ResponseEntity.notFound().build();
        } catch (PdfGenerationException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
    }

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    private Long actorId(Authentication auth) {
        if (auth == null || auth.getPrincipal() == null) return null;
        try {
            return Long.parseLong(auth.getPrincipal().toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** "fr" (default) or "en" — which language to generate the document in, see
     * DocumentTemplateService.renderByName(). Absent from every caller that predates this
     * feature, hence the default rather than a required field. */
    private String lang(Map<String, Object> body) {
        Object v = body.get("lang");
        return v != null ? v.toString() : "fr";
    }

    private Long toLong(Object v) {
        if (v == null) return null;
        if (v instanceof Number) return ((Number) v).longValue();
        try {
            return Long.parseLong(v.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
