package com.daf360.rh.controller;

import com.daf360.rh.domain.enums.InternshipStatus;
import com.daf360.rh.dto.internship.*;
import com.daf360.rh.internship.InternDocumentStore;
import com.daf360.rh.dto.interview.InterviewReportPdfSource;
import com.daf360.rh.service.*;
import com.daf360.rh.service.pdf.PdfDocumentService;
import com.daf360.rh.service.pdf.PdfGenerationException;
import jakarta.servlet.http.HttpServletRequest;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Gestion des stages V1 (spécification du 16/12/2026, design 2026-12-18) et V1.1 (design 2026-12-18-internships-v1.1).
 *
 * Droits, toujours combinés au périmètre pays du rôle vérifié dans les services (hors périmètre = 404) :
 *  - lecture : l'un des 5 codes RH_VIEW_INTERNS, RH_MANAGE_INTERNS, RH_DELETE_INTERN_DOCUMENTS, RH_SET_INTERNSHIP_END_DATE,
 *    RH_MANAGE_INTERN_MEETINGS
 *  - RH_MANAGE_INTERNS : créer / modifier, statuts manuels, clôture, appréciation RH, archivage, ajout de documents
 *  - RH_DELETE_INTERN_DOCUMENTS : supprimer un document · RH_SET_INTERNSHIP_END_DATE : date effective de fin
 *  - RH_MANAGE_INTERN_MEETINGS : planifier / ajouter / annuler / resynchroniser les réunions de suivi (Teams)
 *  - paramètre d'horizon : lecture avec un code stages ou ADMIN_LISTS, écriture ADMIN_LISTS ; questionnaires : ADMIN_LISTS
 *
 * Les endpoints {@code /my-interns*} et {@code /my-meetings*} n'ont PAS de permission : l'encadrant du stage, et lui seul,
 * y accède ({@code /my-meetings/calendar} : les réunions où l'utilisateur est encadrant ou organisateur).
 */
@RestController
@RequestMapping("/api/hr/internships")
@RequiredArgsConstructor
public class InternshipController {

    private static final String READ     = "hasAnyAuthority('RH_VIEW_INTERNS','RH_MANAGE_INTERNS','RH_DELETE_INTERN_DOCUMENTS',"
                                         + "'RH_SET_INTERNSHIP_END_DATE','RH_MANAGE_INTERN_MEETINGS')";
    private static final String MANAGE   = "hasAuthority('RH_MANAGE_INTERNS')";
    private static final String MEETINGS = "hasAuthority('RH_MANAGE_INTERN_MEETINGS')";
    private static final String ADMIN    = "hasAuthority('ADMIN_LISTS')";

    private final InternshipService service;
    private final InternDocumentService documents;
    private final InternshipQueryService queries;
    private final SupervisorInternService supervisor;
    private final HrSettingService settings;
    private final InternMeetingService meetings;
    private final InternQuestionnaireService questionnaires;
    private final InternMeetingPvService meetingPv;
    private final InternProfileService internProfiles;
    /** Dossier + 1er stage (+ profil collaborateur si l'e-mail professionnel est saisi). */
    private final InternCreationService creation;
    private final InternTeamsService teams;
    private final PdfDocumentService pdfDocumentService;

    // ── Liste et dossier ──
    @GetMapping("/interns") @PreAuthorize(READ)
    public List<InternListRowDto> list(@RequestParam(required = false) String q,
            HttpServletRequest request,   // typeId, departmentId, supervisorId : un ou plusieurs (paramètres répétés, voir ids)
            @RequestParam(required = false) List<InternshipStatus> status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "false") boolean archived, @RequestParam(required = false) List<Long> paysId) {
        return queries.list(new InternFilter(q, ids(request, "typeId"), ids(request, "departmentId"), ids(request, "supervisorId"),
                status, from, to, archived, paysId));
    }

    @GetMapping("/interns/{id}") @PreAuthorize(READ)
    public InternDossierDto dossier(@PathVariable Long id) { return service.dossier(id); }

    @PostMapping("/interns") @ResponseStatus(HttpStatus.CREATED) @PreAuthorize(MANAGE)
    public InternDossierDto create(@RequestBody CreateInternRequest req, Authentication auth) { return creation.create(req, actorId(auth)); }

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

    /** V1.1 : le corps porte les réponses au questionnaire RH applicable (obligatoires s'il en existe un). */
    @PostMapping("/internships/{id}/close") @PreAuthorize(MANAGE)
    public InternDossierDto close(@PathVariable Long id, @RequestBody(required = false) CloseRequest r, Authentication auth) {
        return service.close(id, r == null ? List.of() : r.answers(), actorId(auth));
    }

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
    public List<InternDocumentDto> documents(
            HttpServletRequest request,   // typeId, internId, internshipId : un ou plusieurs (paramètres répétés, voir ids)
            @RequestParam(required = false) String q,
            @RequestParam(required = false) List<Long> paysId) {
        return queries.documents(new DocumentFilter(ids(request, "typeId"), ids(request, "internId"), ids(request, "internshipId"),
                q, paysId));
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
            HttpServletRequest request,   // typeId, departmentId, supervisorId : un ou plusieurs (paramètres répétés, voir ids)
            @RequestParam(required = false) List<InternshipStatus> status,
            @RequestParam(defaultValue = "false") boolean archived, @RequestParam(required = false) List<Long> paysId) {
        return queries.planning(new PlanningFilter(from, to, ids(request, "typeId"), ids(request, "departmentId"),
                ids(request, "supervisorId"), status, archived, paysId));
    }

    /** Calendrier du planning : réunions de suivi des stages filtrés, sur [from, to] (62 jours au plus). */
    @GetMapping("/planning/meetings") @PreAuthorize(READ)
    public List<PlanningMeetingDto> planningMeetings(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            HttpServletRequest request,   // typeId, departmentId, supervisorId : un ou plusieurs (paramètres répétés, voir ids)
            @RequestParam(required = false) List<InternshipStatus> status,
            @RequestParam(defaultValue = "false") boolean archived, @RequestParam(required = false) List<Long> paysId) {
        return queries.planningMeetings(new PlanningFilter(from, to, ids(request, "typeId"), ids(request, "departmentId"),
                ids(request, "supervisorId"), status, archived, paysId));
    }

    @GetMapping("/dashboard") @PreAuthorize(READ)
    public DashboardDto dashboard(@RequestParam(required = false) List<Long> paysId) { return queries.dashboard(paysId); }

    @GetMapping("/supervisors") @PreAuthorize(READ)
    public List<SupervisorOptionDto> supervisors(@RequestParam(required = false) Long paysId) { return service.supervisors(paysId); }

    @GetMapping("/pays-options") @PreAuthorize(MANAGE)
    public List<PaysOptionDto> paysOptions() { return service.paysOptions(); }

    @GetMapping("/settings")
    @PreAuthorize("hasAnyAuthority('RH_VIEW_INTERNS','RH_MANAGE_INTERNS','RH_DELETE_INTERN_DOCUMENTS','RH_SET_INTERNSHIP_END_DATE',"
                  + "'RH_MANAGE_INTERN_MEETINGS','ADMIN_LISTS')")
    public InternshipSettingsDto getSettings() { return teams.settings(); }

    @PutMapping("/settings") @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public InternshipSettingsDto putSettings(@RequestBody(required = false) InternshipSettingsDto dto, Authentication auth) {
        if (dto == null || (dto.upcomingDays() == null && dto.teamsEnabled() == null)) settings.setUpcomingDays(0, actorId(auth));
        if (dto != null && dto.upcomingDays() != null) settings.setUpcomingDays(dto.upcomingDays(), actorId(auth));
        if (dto != null && dto.teamsEnabled() != null) settings.setTeamsEnabled(dto.teamsEnabled(), actorId(auth));
        return teams.settings();
    }

    /** Teste Microsoft Graph avec la boîte de l'appelant, sans rien créer. */
    @PostMapping("/settings/teams/test") @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public InternTeamsService.TestResult testTeams(Authentication auth) { return teams.test(actorId(auth)); }

    /** Repousse vers Outlook / Teams les réunions à venir restées sans événement (désactivé ou en échec). */
    @PostMapping("/settings/teams/resync") @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public Map<String, Integer> resyncTeams() { return Map.of("count", teams.resyncUpcoming()); }

    // ── Encadrant (aucune permission : l'affectation suffit) ──
    @GetMapping("/my-interns")
    public List<MyInternDto> myInterns(Authentication auth) { return supervisor.list(actorId(auth)); }

    @GetMapping("/my-interns/{internshipId}")
    public MyInternDto myIntern(@PathVariable Long internshipId, Authentication auth) { return supervisor.detail(internshipId, actorId(auth)); }

    @PutMapping("/my-interns/{internshipId}/appraisal")
    public MyInternDto myAppraisal(@PathVariable Long internshipId, @RequestBody(required = false) TextRequest r, Authentication auth) {
        return supervisor.saveAppraisal(internshipId, r == null ? null : r.text(), actorId(auth));
    }

    /** « Créer son profil » (V161) : compte + fiche collaborateur + contrat Stage conventionné ; corps {"email": "…"}. */
    @PostMapping("/interns/{id}/profile") @PreAuthorize(MANAGE)
    public InternDossierDto createProfile(@PathVariable Long id, @RequestBody(required = false) Map<String, String> body, Authentication auth) {
        return internProfiles.createProfile(id, body == null ? null : body.get("email"), actorId(auth));
    }

    // ── Réunions de suivi (RH) ──
    @GetMapping("/internships/{id}/meetings") @PreAuthorize(READ)
    public List<MeetingDto> meetings(@PathVariable Long id) { return meetings.list(id); }

    @PostMapping("/internships/{id}/meetings/plan") @PreAuthorize(MEETINGS)
    public List<MeetingDto> planMeetings(@PathVariable Long id, @RequestBody(required = false) PlanMeetingsRequest r, Authentication auth) {
        meetings.plan(id, r, actorId(auth));
        return meetings.list(id);
    }

    @PostMapping("/internships/{id}/meetings") @PreAuthorize(MEETINGS)
    public List<MeetingDto> addMeeting(@PathVariable Long id, @RequestBody(required = false) AddMeetingRequest r, Authentication auth) {
        meetings.add(id, r, actorId(auth));
        return meetings.list(id);
    }

    @PostMapping("/meetings/{mid}/cancel") @PreAuthorize(MEETINGS)
    public List<MeetingDto> cancelMeeting(@PathVariable Long mid, @RequestBody(required = false) ReasonRequest r, Authentication auth) {
        return meetings.list(meetings.cancel(mid, r == null ? null : r.reason(), actorId(auth)));
    }

    /** Report d'une seule réunion par le RH (l'encadrant a /my-meetings/{mid}/postpone). */
    @PostMapping("/meetings/{mid}/postpone") @PreAuthorize(MEETINGS)
    public List<MeetingDto> postponeMeeting(@PathVariable Long mid, @RequestBody(required = false) PostponeRequest r, Authentication auth) {
        return meetings.list(meetings.postponeByHr(mid, r, actorId(auth)));
    }

    @PostMapping("/meetings/{mid}/resync") @PreAuthorize(MEETINGS)
    public List<MeetingDto> resyncMeeting(@PathVariable Long mid, Authentication auth) {
        return meetings.list(meetings.resync(mid, actorId(auth)));
    }

    /** « Compte rendu (PDF) » du PV d'une réunion (V160) — lecture RH + périmètre. */
    @GetMapping("/meetings/{mid}/pv/pdf") @PreAuthorize(READ)
    public ResponseEntity<?> meetingPvPdf(@PathVariable Long mid) { return pvPdf(meetingPv.forHr(mid)); }

    // ── Questionnaires (RH) ──
    @GetMapping("/internships/{id}/questionnaires") @PreAuthorize(READ)
    public InternshipQuestionnairesDto questionnaireAnswers(@PathVariable Long id) { return questionnaires.answers(id); }

    @GetMapping("/internships/{id}/hr-questionnaire") @PreAuthorize(MANAGE)
    public QuestionnaireDto hrQuestionnaire(@PathVariable Long id) { return questionnaires.hrQuestionnaire(id); }

    @GetMapping("/question-sets") @PreAuthorize(ADMIN)
    public List<QuestionSetDto> questionSets() { return questionnaires.listSets(); }

    @PostMapping("/question-sets") @ResponseStatus(HttpStatus.CREATED) @PreAuthorize(ADMIN)
    public QuestionSetDto createQuestionSet(@RequestBody(required = false) QuestionSetRequest r, Authentication auth) {
        return questionnaires.create(r, actorId(auth));
    }

    @PutMapping("/question-sets/{sid}") @PreAuthorize(ADMIN)
    public QuestionSetDto updateQuestionSet(@PathVariable Long sid, @RequestBody(required = false) QuestionSetRequest r, Authentication auth) {
        return questionnaires.update(sid, r, actorId(auth));
    }

    @DeleteMapping("/question-sets/{sid}") @ResponseStatus(HttpStatus.NO_CONTENT) @PreAuthorize(ADMIN)
    public void deleteQuestionSet(@PathVariable Long sid) { questionnaires.delete(sid); }

    // ── Page Profils ──
    @GetMapping("/active-profiles") @PreAuthorize(READ)
    public List<InternProfileRowDto> activeProfiles(@RequestParam(required = false) String search,
            @RequestParam(required = false) String department, @RequestParam(required = false) List<Long> pays) {
        return queries.activeProfiles(search, department, pays);
    }

    // ── Encadrant (aucune permission : l'affectation au stage suffit) ──
    @GetMapping("/my-interns/{internshipId}/meetings")
    public List<MeetingDto> myMeetings(@PathVariable Long internshipId, Authentication auth) {
        return meetings.myMeetings(internshipId, actorId(auth));
    }

    @PostMapping("/my-meetings/{mid}/postpone")
    public List<MeetingDto> postpone(@PathVariable Long mid, @RequestBody(required = false) PostponeRequest r, Authentication auth) {
        Long me = actorId(auth);
        return meetings.myMeetings(meetings.postpone(mid, r, me), me);
    }

    @PostMapping("/my-meetings/{mid}/feedback")
    public List<MeetingDto> feedback(@PathVariable Long mid, @RequestBody(required = false) FeedbackRequest r, Authentication auth) {
        Long me = actorId(auth);
        return meetings.myMeetings(meetings.feedback(mid, r, me), me);
    }

    @GetMapping("/my-meetings/{mid}/questionnaire")
    public QuestionnaireDto myQuestionnaire(@PathVariable Long mid, Authentication auth) {
        return meetings.myQuestionnaire(mid, actorId(auth));
    }

    /** Questionnaire « PV de réunion » (V160) applicable à une réunion de l'encadrant. */
    @GetMapping("/my-meetings/{mid}/pv-questionnaire")
    public QuestionnaireDto myPvQuestionnaire(@PathVariable Long mid, Authentication auth) {
        return meetings.myPvQuestionnaire(mid, actorId(auth));
    }

    /** Compte rendu PDF de son propre PV. */
    @GetMapping("/my-meetings/{mid}/pv/pdf")
    public ResponseEntity<?> myMeetingPvPdf(@PathVariable Long mid, Authentication auth) {
        return pvPdf(meetingPv.forSupervisor(mid, actorId(auth)));
    }

    private ResponseEntity<?> pvPdf(InterviewReportPdfSource source) {
        try {
            byte[] pdf = pdfDocumentService.generateInterviewReportPdf(source);
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"pv-reunion-suivi-"
                            + source.interviewId() + "-" + source.reportRank() + ".pdf\"")
                    .body(pdf);
        } catch (PdfGenerationException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", e.getMessage()));
        }
    }

    @GetMapping("/my-meetings/calendar")
    public List<MeetingCalendarItemDto> myCalendar(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, Authentication auth) {
        return meetings.calendar(actorId(auth), from, to);
    }

    /**
     * Identifiants d'un filtre à choix multiple : paramètre répété ({@code typeId=3&typeId=7}), une seule
     * valeur pour les anciens appelants. Lu à la main : un {@code List<Long>} de Spring découperait aussi
     * sur les virgules. Une valeur non numérique répond 400, comme l'ancien {@code @RequestParam Long}.
     */
    private static List<Long> ids(HttpServletRequest request, String name) {
        String[] values = request.getParameterValues(name);
        if (values == null) return List.of();
        List<Long> out = new ArrayList<>();
        for (String v : values) {
            if (v == null || v.isBlank()) continue;
            try {
                out.add(Long.valueOf(v.trim()));
            } catch (NumberFormatException e) {
                throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, name + " invalide : " + v);
            }
        }
        return out;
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
