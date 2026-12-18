package com.daf360.rh.controller;

import com.daf360.rh.domain.enums.InternshipStatus;
import com.daf360.rh.dto.internship.*;
import com.daf360.rh.internship.InternDocumentStore;
import com.daf360.rh.service.*;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

/**
 * Gestion des stages V1 (spécification du 16/12/2026, design 2026-12-18).
 *
 * Droits, toujours combinés au périmètre pays du rôle vérifié dans les services (hors périmètre = 404) :
 *  - lecture : l'un des 4 codes RH_VIEW_INTERNS, RH_MANAGE_INTERNS, RH_DELETE_INTERN_DOCUMENTS, RH_SET_INTERNSHIP_END_DATE
 *  - RH_MANAGE_INTERNS : créer / modifier, statuts manuels, clôture, appréciation RH, archivage, ajout de documents
 *  - RH_DELETE_INTERN_DOCUMENTS : supprimer un document · RH_SET_INTERNSHIP_END_DATE : date effective de fin
 *  - paramètre d'horizon : lecture avec un code stages ou ADMIN_LISTS, écriture ADMIN_LISTS
 *
 * Les endpoints {@code /my-interns*} n'ont PAS de permission : l'encadrant du stage, et lui seul, y accède.
 */
@RestController
@RequestMapping("/api/hr/internships")
@RequiredArgsConstructor
public class InternshipController {

    private static final String READ   = "hasAnyAuthority('RH_VIEW_INTERNS','RH_MANAGE_INTERNS','RH_DELETE_INTERN_DOCUMENTS','RH_SET_INTERNSHIP_END_DATE')";
    private static final String MANAGE = "hasAuthority('RH_MANAGE_INTERNS')";

    private final InternshipService service;
    private final InternDocumentService documents;
    private final InternshipQueryService queries;
    private final SupervisorInternService supervisor;
    private final HrSettingService settings;

    // ── Liste et dossier ──
    @GetMapping("/interns") @PreAuthorize(READ)
    public List<InternListRowDto> list(@RequestParam(required = false) String q, @RequestParam(required = false) Long typeId,
            @RequestParam(required = false) Long departmentId, @RequestParam(required = false) Long supervisorId,
            @RequestParam(required = false) List<InternshipStatus> status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "false") boolean archived, @RequestParam(required = false) List<Long> paysId) {
        return queries.list(new InternFilter(q, typeId, departmentId, supervisorId, status, from, to, archived, paysId));
    }

    @GetMapping("/interns/{id}") @PreAuthorize(READ)
    public InternDossierDto dossier(@PathVariable Long id) { return service.dossier(id); }

    @PostMapping("/interns") @ResponseStatus(HttpStatus.CREATED) @PreAuthorize(MANAGE)
    public InternDossierDto create(@RequestBody CreateInternRequest req, Authentication auth) { return service.create(req, actorId(auth)); }

    @PutMapping("/interns/{id}") @PreAuthorize(MANAGE)
    public InternDossierDto updateIntern(@PathVariable Long id, @RequestBody InternIdentityRequest req, Authentication auth) {
        return service.updateIntern(id, req, actorId(auth));
    }

    @PostMapping("/interns/{id}/internships") @ResponseStatus(HttpStatus.CREATED) @PreAuthorize(MANAGE)
    public InternDossierDto addInternship(@PathVariable Long id, @RequestBody InternshipRequest req, Authentication auth) {
        return service.addInternship(id, req, actorId(auth));
    }

    @PostMapping("/interns/{id}/archive") @PreAuthorize(MANAGE)
    public InternDossierDto archive(@PathVariable Long id, Authentication auth) { return service.archive(id, actorId(auth)); }

    @PostMapping("/interns/{id}/unarchive") @PreAuthorize(MANAGE)
    public InternDossierDto unarchive(@PathVariable Long id, Authentication auth) { return service.unarchive(id, actorId(auth)); }

    // ── Stage ──
    @PutMapping("/internships/{id}") @PreAuthorize(MANAGE)
    public InternDossierDto updateInternship(@PathVariable Long id, @RequestBody InternshipRequest req, Authentication auth) {
        return service.updateInternship(id, req, actorId(auth));
    }

    @PostMapping("/internships/{id}/suspend") @PreAuthorize(MANAGE)
    public InternDossierDto suspend(@PathVariable Long id, @RequestBody(required = false) ReasonRequest r, Authentication auth) {
        return service.suspend(id, r == null ? null : r.reason(), actorId(auth));
    }

    @PostMapping("/internships/{id}/cancel") @PreAuthorize(MANAGE)
    public InternDossierDto cancel(@PathVariable Long id, @RequestBody(required = false) ReasonRequest r, Authentication auth) {
        return service.cancel(id, r == null ? null : r.reason(), actorId(auth));
    }

    @PostMapping("/internships/{id}/resume") @PreAuthorize(MANAGE)
    public InternDossierDto resume(@PathVariable Long id, Authentication auth) { return service.resume(id, actorId(auth)); }

    @PostMapping("/internships/{id}/close") @PreAuthorize(MANAGE)
    public InternDossierDto close(@PathVariable Long id, Authentication auth) { return service.close(id, List.of(), actorId(auth)); }

    @PostMapping("/internships/{id}/reopen") @PreAuthorize(MANAGE)
    public InternDossierDto reopen(@PathVariable Long id, Authentication auth) { return service.reopen(id, actorId(auth)); }

    @PutMapping("/internships/{id}/actual-end-date") @PreAuthorize("hasAuthority('RH_SET_INTERNSHIP_END_DATE')")
    public InternDossierDto actualEndDate(@PathVariable Long id, @RequestBody(required = false) DateRequest r, Authentication auth) {
        return service.setActualEndDate(id, r == null ? null : r.date(), actorId(auth));
    }

    @PutMapping("/internships/{id}/hr-appraisal") @PreAuthorize(MANAGE)
    public InternDossierDto hrAppraisal(@PathVariable Long id, @RequestBody(required = false) TextRequest r, Authentication auth) {
        return service.setHrAppraisal(id, r == null ? null : r.text(), actorId(auth));
    }

    // ── Documents ──
    @GetMapping("/documents") @PreAuthorize(READ)
    public List<InternDocumentDto> documents(@RequestParam(required = false) Long typeId, @RequestParam(required = false) Long internId,
            @RequestParam(required = false) Long internshipId, @RequestParam(required = false) String q,
            @RequestParam(required = false) List<Long> paysId) {
        return queries.documents(new DocumentFilter(typeId, internId, internshipId, q, paysId));
    }

    @PostMapping(value = "/interns/{id}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED) @PreAuthorize(MANAGE)
    public InternDocumentDto upload(@PathVariable Long id, @RequestPart("file") MultipartFile file,
                                    @RequestParam(required = false) Long typeId, @RequestParam(required = false) Long internshipId,
                                    Authentication auth) {
        return documents.upload(id, typeId, internshipId, file, actorId(auth));
    }

    /** Consultation (inline) ou téléchargement (?download=true). */
    @GetMapping("/documents/{docId}") @PreAuthorize(READ)
    public ResponseEntity<byte[]> download(@PathVariable Long docId, @RequestParam(defaultValue = "false") boolean download) {
        InternDocumentStore.Payload p = documents.download(docId);
        ContentDisposition cd = (download ? ContentDisposition.attachment() : ContentDisposition.inline())
                .filename(p.name(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(p.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, cd.toString()).body(p.bytes());
    }

    @DeleteMapping("/documents/{docId}") @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('RH_DELETE_INTERN_DOCUMENTS')")
    public void deleteDocument(@PathVariable Long docId, Authentication auth) { documents.delete(docId, actorId(auth)); }

    // ── Planning, tableau de bord, référentiels ──
    @GetMapping("/planning") @PreAuthorize(READ)
    public List<PlanningItemDto> planning(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Long typeId, @RequestParam(required = false) Long departmentId,
            @RequestParam(required = false) Long supervisorId, @RequestParam(required = false) List<InternshipStatus> status,
            @RequestParam(defaultValue = "false") boolean archived, @RequestParam(required = false) List<Long> paysId) {
        return queries.planning(new PlanningFilter(from, to, typeId, departmentId, supervisorId, status, archived, paysId));
    }

    @GetMapping("/dashboard") @PreAuthorize(READ)
    public DashboardDto dashboard(@RequestParam(required = false) List<Long> paysId) { return queries.dashboard(paysId); }

    @GetMapping("/supervisors") @PreAuthorize(READ)
    public List<SupervisorOptionDto> supervisors(@RequestParam(required = false) Long paysId) { return service.supervisors(paysId); }

    @GetMapping("/pays-options") @PreAuthorize(MANAGE)
    public List<PaysOptionDto> paysOptions() { return service.paysOptions(); }

    @GetMapping("/settings")
    @PreAuthorize("hasAnyAuthority('RH_VIEW_INTERNS','RH_MANAGE_INTERNS','RH_DELETE_INTERN_DOCUMENTS','RH_SET_INTERNSHIP_END_DATE','ADMIN_LISTS')")
    public InternshipSettingsDto getSettings() { return new InternshipSettingsDto(settings.upcomingDays()); }

    @PutMapping("/settings") @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public InternshipSettingsDto putSettings(@RequestBody(required = false) InternshipSettingsDto dto, Authentication auth) {
        return new InternshipSettingsDto(settings.setUpcomingDays(dto == null ? 0 : dto.upcomingDays(), actorId(auth)));
    }

    // ── Encadrant (aucune permission : l'affectation suffit) ──
    @GetMapping("/my-interns")
    public List<MyInternDto> myInterns(Authentication auth) { return supervisor.list(actorId(auth)); }

    @GetMapping("/my-interns/{internshipId}")
    public MyInternDto myIntern(@PathVariable Long internshipId, Authentication auth) { return supervisor.detail(internshipId, actorId(auth)); }

    @PutMapping("/my-interns/{internshipId}/appraisal")
    public MyInternDto myAppraisal(@PathVariable Long internshipId, @RequestBody(required = false) TextRequest r, Authentication auth) {
        return supervisor.saveAppraisal(internshipId, r == null ? null : r.text(), actorId(auth));
    }

    /** JWT subject, WITHOUT a fallback (same as MissionController): the id decides who acts and who supervises. */
    private Long actorId(Authentication auth) {
        if (auth == null || auth.getPrincipal() == null) {
            throw new org.springframework.security.access.AccessDeniedException("Utilisateur non authentifié");
        }
        try {
            return Long.valueOf(auth.getPrincipal().toString());
        } catch (NumberFormatException e) {
            throw new org.springframework.security.access.AccessDeniedException("Identité utilisateur illisible");
        }
    }
}
