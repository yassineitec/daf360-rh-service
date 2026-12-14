package com.daf360.rh.controller;

import com.daf360.rh.common.DocumentVariableCatalog;
import com.daf360.rh.dto.document.*;
import com.daf360.rh.security.TenantContext;
import com.daf360.rh.security.TenantService;
import com.daf360.rh.service.DocumentTemplateService;
import com.daf360.rh.service.pdf.PdfGenerationException;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * « Maquettes documents » (/rh/admin?tab=document-templates). Permissions review RH-050: the
 * whole controller had NO permission check — any signed-in user could list, create, edit and
 * disable the templates of their entity, and render one (or raw HTML) against ANY employee
 * profile, so a template holding {{employee.salary}} printed anybody's salary. Every endpoint
 * now needs RH_ADMIN_DOCUMENT_TEMPLATES, and a profile outside the caller's entities is
 * refused (DocumentTemplateService.requireProfileInScope). The production renders
 * (PdfDocumentService → renderByName) do not go through this controller.
 */
@RestController
@RequiredArgsConstructor
@PreAuthorize("hasAuthority('RH_ADMIN_DOCUMENT_TEMPLATES')")
public class DocumentTemplateController {

    private final DocumentTemplateService svc;
    private final TenantService           tenantService;

    // ── Catalog ───────────────────────────────────────────────────────────────

    @GetMapping("/api/hr/admin/document-templates/variables")
    public List<DocumentVariableCatalog.VariableDef> getVariables() {
        return svc.getVariableCatalog();
    }

    // ── CRUD ──────────────────────────────────────────────────────────────────

    @GetMapping("/api/hr/admin/document-templates")
    public List<DocumentTemplateDto> list(
            @RequestParam(required = false) Long    paysId,
            @RequestParam(required = false) String  category,
            @RequestParam(defaultValue = "false")   boolean includeInactive) {
        // Périmètre du rôle, plus la permission admin (voir TenantService.resolvePays).
        Long effectivePaysId = tenantService.resolvePays(paysId);
        return svc.list(effectivePaysId, category, includeInactive);
    }

    @GetMapping("/api/hr/admin/document-templates/{id}")
    public DocumentTemplateDto getById(@PathVariable Long id) {
        return svc.getById(id);
    }

    @PostMapping("/api/hr/admin/document-templates")
    @ResponseStatus(HttpStatus.CREATED)
    public DocumentTemplateDto create(
            @RequestBody @Valid SaveDocumentTemplateDto dto,
            Authentication auth) {
        return svc.create(dto, actorId(auth));
    }

    @PutMapping("/api/hr/admin/document-templates/{id}")
    public DocumentTemplateDto update(
            @PathVariable Long id,
            @RequestBody @Valid SaveDocumentTemplateDto dto) {
        return svc.update(id, dto);
    }

    @PatchMapping("/api/hr/admin/document-templates/{id}/toggle-active")
    public DocumentTemplateDto toggleActive(@PathVariable Long id) {
        return svc.toggleActive(id);
    }

    @DeleteMapping("/api/hr/admin/document-templates/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        svc.delete(id);
    }

    // ── Render ────────────────────────────────────────────────────────────────

    @PostMapping("/api/hr/admin/document-templates/{id}/render")
    public ResponseEntity<byte[]> render(
            @PathVariable Long id,
            @RequestBody RenderTemplateRequest req) {
        try {
            byte[]      pdf  = svc.render(id, req.getEmployeeProfileId());
            DocumentTemplateDto tmpl = svc.getById(id);
            String filename = tmpl.getName().replaceAll("[^a-zA-Z0-9\\-_]", "_") + ".pdf";
            return pdfResponse(pdf, filename);
        } catch (PdfGenerationException ex) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
    }

    @PostMapping("/api/hr/admin/document-templates/preview-raw")
    public ResponseEntity<byte[]> previewRaw(@RequestBody @Valid PreviewRawRequest req) {
        try {
            byte[] pdf = svc.previewRaw(req.getHtmlContent(), req.getPaysId(), req.getEmployeeProfileId(), req.getLang());
            return pdfResponse(pdf, "apercu.pdf");
        } catch (PdfGenerationException ex) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
    }

    // ── Helper ────────────────────────────────────────────────────────────────

    private ResponseEntity<byte[]> pdfResponse(byte[] pdf, String filename) {
        return ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_PDF)
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
            .body(pdf);
    }

    private Long actorId(Authentication auth) {
        if (auth == null) return null;
        try { return Long.parseLong(auth.getName()); } catch (NumberFormatException e) { return null; }
    }
}
