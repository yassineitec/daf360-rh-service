package com.daf360.rh.controller;

import com.daf360.rh.domain.enums.CandidateStatus;
import com.daf360.rh.dto.candidate.*;
import com.daf360.rh.dto.email.CandidateEmailDtos;
import com.daf360.rh.dto.offer.CreateOfferRequest;
import com.daf360.rh.dto.offer.OfferResponse;
import com.daf360.rh.dto.offer.RejectOfferRequest;
import com.daf360.rh.service.CandidateService;
import com.daf360.rh.service.OfferService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;

@RestController
@RequestMapping("/api/hr/candidates")
@RequiredArgsConstructor
public class CandidateController {

    private final CandidateService candidateService;
    private final OfferService offerService;
    private final com.daf360.rh.service.CandidateHistoryService candidateHistoryService;
    private final com.daf360.rh.history.CandidateActivityService candidateActivityService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    // « Nouveau candidat » — review RH-004: CREATE_CANDIDATE, the code that shows the button
    // (was HR_ONBOARDING: a CREATE_CANDIDATE-only user saw the button and got a 403). V145
    // grants CREATE_CANDIDATE to the HR_ONBOARDING roles so nobody loses creation.
    @PreAuthorize("hasPermission(null, 'CREATE_CANDIDATE')")
    public CandidateResponse create(@Valid @RequestBody CreateCandidateRequest request,
                                    Authentication auth) {
        return candidateService.createCandidate(request, actorId(auth));
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('VIEW_CANDIDATES','HR_ONBOARDING','IT_PROVISIONING','ADMIN_ROLES')")
    public Page<CandidateListItem> list(
            // status / departmentId / demandId : un ou plusieurs (paramètres répétés, panneau
            // Filtres en multi-sélection), lus plus bas — une seule valeur reste acceptée.
            @RequestParam(required = false) String stage,
            // Un ou plusieurs pays (drapeaux de la navbar) : paysId=179,64.
            @RequestParam(required = false) java.util.List<Long> paysId,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "false") boolean spontaneous,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate createdFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate createdTo,
            @PageableDefault(size = 12) Pageable pageable,
            jakarta.servlet.http.HttpServletRequest request) {
        List<CandidateStatus> statuses = new java.util.ArrayList<>();
        for (String s : multi(request, "status")) {
            try { statuses.add(CandidateStatus.valueOf(s.trim())); } catch (IllegalArgumentException ignored) { }
        }
        return candidateService.listCandidates(statuses, stage, paysId, search,
                new CandidateListFilter(multiIds(request, "departmentId"), multiIds(request, "demandId"),
                        spontaneous, createdFrom, createdTo),
                pageable);
    }

    /** KPI tiles for the /candidates dashboard (total + growth, avg delay, urgent positions). */
    @GetMapping("/stats/dashboard")
    // Review RH-010: the KPI row of Pipeline RH — the Candidat column's codes. It had no check
    // (any logged-in user got the counts).
    @PreAuthorize("hasAnyAuthority('VIEW_CANDIDATES','CREATE_CANDIDATE','RH_HIRE_CANDIDATE','HR_ONBOARDING')")
    public CandidateDashboardStats dashboardStats(
            @RequestParam(required = false) java.util.List<Long> paysId) {
        return candidateService.getDashboardStats(paysId);
    }

    /**
     * HR_ONBOARDING / IT_PROVISIONING as before, or — since V132 — a member of one of this
     * candidate's interview panels, who is served a reduced record (no salary, no identity
     * documents, no IT). Checked in the service: it depends on the row, not the caller alone.
     */
    @GetMapping("/{id}")
    public CandidateResponse get(@PathVariable Long id) {
        return candidateService.getCandidateForViewer(id);
    }

    /**
     * What the caller may do on this candidate — the frontend route guard asks before opening
     * the page, so an interviewer with no RH code is let in and anyone else is sent to
     * /forbidden instead of landing on a page of 403s.
     */
    @GetMapping("/{id}/access")
    public CandidateAccessDto access(@PathVariable Long id) {
        return candidateService.accessOf(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasPermission(null, 'HR_ONBOARDING')")
    public CandidateResponse update(@PathVariable Long id,
                                    @Valid @RequestBody UpdateCandidateRequest request,
                                    Authentication auth) {
        return candidateService.updateCandidate(id, request, actorId(auth));
    }

    // « Valider la candidature » / « Mettre fin » — review RH-009: ACCEPT_REJECT_CANDIDATE, the
    // code every screen shows the buttons with (was HR_ONBOARDING: 403 for the code holder,
    // hidden buttons for HR_ONBOARDING). V146 grants it to the HR_ONBOARDING roles.
    @PostMapping("/{id}/accept")
    @PreAuthorize("hasPermission(null, 'ACCEPT_REJECT_CANDIDATE')")
    public CandidateResponse accept(@PathVariable Long id, Authentication auth) {
        return candidateService.acceptCandidate(id, actorId(auth));
    }

    @PostMapping("/{id}/reject")
    @PreAuthorize("hasPermission(null, 'ACCEPT_REJECT_CANDIDATE')")
    public CandidateResponse reject(@PathVariable Long id,
                                    @Valid @RequestBody RejectCandidateRequest request,
                                    Authentication auth) {
        return candidateService.rejectCandidate(id, request, actorId(auth));
    }

    /** Upload CV (PDF / DOC / DOCX, max 10 MB). Replaces any previous file. */
    @PostMapping(value = "/{id}/cv", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    // Review RH-004 adds CREATE_CANDIDATE: the creation form uploads the CV right after
    // POST /candidates — without it a creator's CV was refused.
    @PreAuthorize("hasPermission(null, 'EDIT_CANDIDATE') or hasPermission(null, 'HR_ONBOARDING')"
            + " or hasPermission(null, 'CREATE_CANDIDATE')")
    public CandidateResponse uploadCv(@PathVariable Long id,
                                      @RequestParam("file") MultipartFile file,
                                      Authentication auth) {
        return candidateService.uploadCv(id, file, actorId(auth));
    }

    /** Download the candidate's CV file. */
    @GetMapping("/{id}/cv")
    public ResponseEntity<Resource> downloadCv(@PathVariable Long id) {
        // VIEW_CANDIDATES / HR_ONBOARDING, or a panel member (V132) — checked in the service.
        Resource resource = candidateService.downloadCvForViewer(id);
        String filename  = resource.getFilename() != null ? resource.getFilename() : "cv";
        // Strip UUID prefix (uuid_originalname.pdf → originalname.pdf)
        String displayName = filename.contains("_") ? filename.substring(filename.indexOf('_') + 1) : filename;

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(displayName).build().toString())
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(resource);
    }

    @PostMapping("/{id}/hire")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasPermission(null, 'RH_HIRE_CANDIDATE')")
    public HireCandidateResponse hire(@PathVariable Long id,
                                      @Valid @RequestBody HireCandidateRequest request,
                                      Authentication auth) {
        return candidateService.hireCandidate(id, request, actorId(auth));
    }

    // ── Offer / negotiation stage ───────────────────────────────────────────
    /** The candidate's CURRENT offer round (404 if none was ever drafted). */
    @GetMapping("/{id}/offer")
    @PreAuthorize(OFFER_READERS)
    public OfferResponse getOffer(@PathVariable Long id) {
        return offerService.getByCandidate(id);
    }

    /**
     * The two offer reads had no guard at all. Harmless while only candidate staff could reach
     * a candidate, but V132 lets an interviewer with no RH code open the record — and an offer
     * round is salary. Whoever could open the candidate page before keeps reading it.
     */
    private static final String OFFER_READERS =
            "hasAnyAuthority('VIEW_CANDIDATES','HR_ONBOARDING','EDIT_CANDIDATE','CREATE_CANDIDATE',"
            + "'IT_PROVISIONING','RH_HIRE_CANDIDATE','APPROVE_HIRING_COST')";

    /** Every round, newest first — the negotiation history (V98). */
    @GetMapping("/{id}/offer/rounds")
    @PreAuthorize(OFFER_READERS)
    public List<OfferResponse> getOfferRounds(@PathVariable Long id) {
        return offerService.getRounds(id);
    }

    /**
     * Draft an offer round — the first one, or a renegotiation superseding the current one.
     *
     * <p>Sends nothing to the candidate: the round is created DRAFT and goes to the finance
     * approval queue. Was `sendOffer`, and the rename is the point — an offer is now costed
     * and approved before anyone hears about it.
     */
    @PostMapping("/{id}/offer")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasPermission(null, 'RH_HIRE_CANDIDATE')")
    public OfferResponse draftOffer(@PathVariable Long id,
                                    @Valid @RequestBody CreateOfferRequest request,
                                    Authentication auth) {
        return offerService.draftOffer(id, request, actorId(auth));
    }

    /**
     * Renegotiate — same thing as drafting, since a revision IS a new round. Kept as PUT so
     * the existing frontend call site stays valid.
     */
    @PutMapping("/{id}/offer")
    @PreAuthorize("hasPermission(null, 'RH_HIRE_CANDIDATE')")
    public OfferResponse renegotiateOffer(@PathVariable Long id,
                                          @Valid @RequestBody CreateOfferRequest request,
                                          Authentication auth) {
        return offerService.draftOffer(id, request, actorId(auth));
    }

    /** The offer email as it would leave now — the entity's template, rendered (V134). */
    @GetMapping("/{id}/offer/email-preview")
    @PreAuthorize("hasPermission(null, 'RH_HIRE_CANDIDATE')")
    public CandidateEmailDtos.EmailPreviewDto previewOfferEmail(@PathVariable Long id) {
        return offerService.previewOfferEmail(id);
    }

    /**
     * Extend the approved DRAFT round to the candidate → candidate OFFER_SENT, offer emailed.
     * The body carries RH's edited subject / body; absent (older clients) ⇒ the template.
     */
    @PostMapping("/{id}/offer/send")
    @PreAuthorize("hasPermission(null, 'RH_HIRE_CANDIDATE')")
    public OfferResponse sendOffer(@PathVariable Long id,
                                   @Valid @RequestBody(required = false) CandidateEmailDtos.SendOfferRequest request,
                                   Authentication auth) {
        return offerService.sendOffer(id, actorId(auth),
                request != null ? request.emailSubject() : null,
                request != null ? request.emailBody() : null);
    }

    /** Candidate accepts the offer → begins IT provisioning. */
    @PostMapping("/{id}/offer/accept")
    @PreAuthorize("hasPermission(null, 'RH_HIRE_CANDIDATE')")
    public OfferResponse acceptOffer(@PathVariable Long id, Authentication auth) {
        return offerService.acceptOffer(id, actorId(auth));
    }

    /** Candidate declines (or RH withdraws) the offer → candidate REJECTED. */
    @PostMapping("/{id}/offer/reject")
    @PreAuthorize("hasPermission(null, 'RH_HIRE_CANDIDATE')")
    public OfferResponse rejectOffer(@PathVariable Long id,
                                     @Valid @RequestBody RejectOfferRequest request,
                                     Authentication auth) {
        return offerService.rejectOffer(id, request, actorId(auth));
    }

    /**
     * « Historique » tab of /rh/candidates — every action on every candidature of the
     * caller's entities, newest first, with its actor. [from, to] are calendar days (both
     * included); without them, the last 12 months. Status and search are filtered by the screen.
     */
    @GetMapping("/history")
    // Review RH-005: the codes of the « Candidats » page (RH-004) — RH_HIRE_CANDIDATE opens
    // the page so it reads the tab; EDIT_CANDIDATE / ADMIN_ROLES no longer reach it.
    @PreAuthorize("hasAnyAuthority('VIEW_CANDIDATES','CREATE_CANDIDATE','RH_HIRE_CANDIDATE','HR_ONBOARDING')")
    public List<CandidateHistoryItem> getGlobalHistory(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) List<Long> paysId) {   // drapeaux de la navbar
        return candidateHistoryService.globalHistory(from, to, paysId);
    }

    /**
     * One candidate's actions, newest first — the candidate page's step rail and the decision
     * drawer of /rh/candidates/list.
     */
    /** « Activité » panel of the candidate page — same sources, in the shared feed shape. */
    // Review RH-009 adds the other codes of the candidate page (it shows both: step rail +
    // « Activité »). HR_UPDATE_PROFILE / ADMIN_ROLES kept: other screens read them too.
    @GetMapping("/{id}/activite")
    @PreAuthorize(CANDIDATE_TRAIL_READERS)
    public List<com.daf360.rh.history.ProfileHistoryService.Entry> getActivity(@PathVariable Long id) {
        return candidateActivityService.getActivity(id);
    }

    private static final String CANDIDATE_TRAIL_READERS =
            "hasAnyAuthority('VIEW_CANDIDATES','HR_ONBOARDING','IT_PROVISIONING','RH_HIRE_CANDIDATE',"
            + "'ACCEPT_REJECT_CANDIDATE','RH_MANAGE_INTERVIEWS','RH_VALIDATE_INTERVIEW','RH_VIEW_INTERVIEW_REPORTS',"
            + "'HR_UPDATE_PROFILE','ADMIN_ROLES','APPROVE_HIRING_COST')";

    @GetMapping("/{id}/history")
    @PreAuthorize(CANDIDATE_TRAIL_READERS)
    public ResponseEntity<List<CandidateHistoryItem>> getHistory(@PathVariable Long id) {
        return ResponseEntity.ok(candidateHistoryService.history(id));
    }

    /** JWT sub = String.valueOf(userId) — see portal JwtTokenService. */
    private Long actorId(Authentication auth) {
        if (auth == null || auth.getPrincipal() == null) return 1L;
        try {
            return Long.valueOf(auth.getPrincipal().toString());
        } catch (NumberFormatException e) {
            return 1L;
        }
    }

    /**
     * Every value of a repeated query param (`status=a&status=b`), as sent — never split on
     * commas, comme sur la liste des profils.
     */
    private static List<String> multi(jakarta.servlet.http.HttpServletRequest request, String name) {
        String[] values = request.getParameterValues(name);
        return values == null ? List.of() : List.of(values);
    }

    /** Les ids d'un paramètre répété ; une valeur non numérique est ignorée. */
    private static List<Long> multiIds(jakarta.servlet.http.HttpServletRequest request, String name) {
        List<Long> ids = new java.util.ArrayList<>();
        for (String v : multi(request, name)) {
            try { ids.add(Long.valueOf(v.trim())); } catch (NumberFormatException ignored) { }
        }
        return ids;
    }
}
