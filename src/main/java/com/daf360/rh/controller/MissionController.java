package com.daf360.rh.controller;

import com.daf360.rh.domain.enums.MissionScope;
import com.daf360.rh.domain.enums.MissionStatus;
import com.daf360.rh.dto.mission.*;
import com.daf360.rh.export.XlsxExport;
import com.daf360.rh.mission.MissionAttachmentStore;
import com.daf360.rh.mission.city.CitySearchService;
import com.daf360.rh.mission.city.CitySuggestion;
import com.daf360.rh.service.MissionExpenseService;
import com.daf360.rh.service.MissionService;
import jakarta.validation.Valid;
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
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * Missions v3 (spécification fonctionnelle « Gestion des missions »).
 *
 * Permissions (axe 2), toujours combinées au périmètre (axe 1) vérifié dans le service :
 *  - {@code RH_CREATE_MISSION} ajouter · {@code RH_VIEW_MISSIONS} / {@code RH_VIEW_ALL_MISSIONS} consulter
 *  - {@code RH_EDIT_MISSION} · {@code RH_VALIDATE_MISSION} · {@code RH_REFUSE_MISSION} · {@code RH_POSTPONE_MISSION}
 *  - {@code RH_MANAGE_MISSION_BILLETERIE} frais (lignes, justificatifs, soumission)
 *  - {@code FACT_APPROVE_MISSION_COST} validation finance (facturation-frontend appelle ce service directement)
 *
 * Les endpoints {@code /my*} n'ont PAS de permission : chaque collaborateur lit ses propres
 * missions validées / terminées, le service vérifie que la mission est la sienne.
 */
@RestController
@RequestMapping("/api/hr/missions")
@RequiredArgsConstructor
public class MissionController {

    private static final String VIEW = "hasAnyAuthority('RH_CREATE_MISSION','RH_VIEW_MISSIONS','RH_VIEW_ALL_MISSIONS')";

    private final MissionService service;
    private final MissionExpenseService expenseService;
    private final CitySearchService citySearch;

    // ── Gestion des missions ──────────────────────────────────────────────────

    /** Every active employee of the caller's country scope — who they may plan a mission for. */
    @GetMapping("/eligible-employees")
    @PreAuthorize("hasAnyAuthority('RH_CREATE_MISSION','RH_EDIT_MISSION')")
    public List<MissionEligibleEmployeeDto> eligibleEmployees(Authentication auth) {
        return service.eligibleEmployees(actorId(auth));
    }

    /**
     * « Ville de destination » suggestions: cities of {@code country} (ISO alpha-2) matching
     * {@code q}. Proxied so the provider key never reaches the browser; empty list when the
     * provider is off or failing — the field stays free text.
     */
    @GetMapping("/cities")
    @PreAuthorize("hasAnyAuthority('RH_CREATE_MISSION','RH_EDIT_MISSION')")
    public List<CitySuggestion> cities(@RequestParam String country, @RequestParam String q) {
        return citySearch.search(country, q);
    }

    @GetMapping
    @PreAuthorize(VIEW)
    public List<MissionDto> list(@RequestParam(required = false) List<Long> paysId,
                                 @RequestParam(required = false) Long employeeId,
                                 @RequestParam(required = false) MissionScope scope,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                 @RequestParam(required = false) List<MissionStatus> status,
                                 Authentication auth) {
        return service.list(new MissionFilter(paysId, employeeId, scope, from, to, status), actorId(auth));
    }

    /**
     * Excel file of what a missions screen shows (see {@link MissionExportRequest}). Any right
     * that opens one of the three screens may export it.
     */
    @PostMapping("/export")
    @PreAuthorize("hasAnyAuthority('RH_CREATE_MISSION','RH_VIEW_MISSIONS','RH_VIEW_ALL_MISSIONS','RH_MANAGE_MISSION_BILLETERIE')")
    public ResponseEntity<byte[]> export(@Valid @RequestBody MissionExportRequest request) {
        List<List<Object>> rows = request.rows().stream()
                .map(row -> row.stream().limit(request.headers().size()).map(MissionController::exportCell).toList())
                .toList();
        return XlsxExport.response(request.fileName(), request.sheetName(), request.headers(), rows);
    }

    /** An ISO day becomes a date cell; numbers and booleans stay typed; anything else is text. */
    static Object exportCell(Object v) {
        if (v == null || v instanceof Number || v instanceof Boolean) return v;
        String s = v.toString();
        if (s.length() == 10 && s.charAt(4) == '-' && s.charAt(7) == '-') {
            try { return LocalDate.parse(s); } catch (DateTimeParseException ignored) { /* text */ }
        }
        return s;
    }

    @GetMapping("/calendar")
    @PreAuthorize(VIEW)
    public List<MissionCalendarEventDto> calendar(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                                  @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                                  @RequestParam(required = false) List<Long> paysId,
                                                  @RequestParam(required = false) Long employeeId,
                                                  @RequestParam(required = false) MissionScope scope,
                                                  @RequestParam(required = false) List<MissionStatus> status,
                                                  Authentication auth) {
        return service.calendar(new MissionFilter(paysId, employeeId, scope, from, to, status), actorId(auth));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('RH_CREATE_MISSION')")
    public MissionDto create(@Valid @RequestBody CreateMissionRequest request, Authentication auth) {
        return service.create(request, actorId(auth));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('RH_EDIT_MISSION')")
    public MissionDto update(@PathVariable Long id, @Valid @RequestBody CreateMissionRequest request, Authentication auth) {
        return service.update(id, request, actorId(auth));
    }

    @PostMapping("/{id}/validate")
    @PreAuthorize("hasAuthority('RH_VALIDATE_MISSION')")
    public MissionDto validate(@PathVariable Long id, Authentication auth) {
        return service.validate(id, actorId(auth));
    }

    @PostMapping("/{id}/refuse")
    @PreAuthorize("hasAuthority('RH_REFUSE_MISSION')")
    public MissionDto refuse(@PathVariable Long id, @Valid @RequestBody MissionDecisionRequest request, Authentication auth) {
        return service.refuse(id, request.getNotes(), actorId(auth));
    }

    @PostMapping("/{id}/postpone")
    @PreAuthorize("hasAuthority('RH_POSTPONE_MISSION')")
    public MissionDto postpone(@PathVariable Long id, @Valid @RequestBody PostponeMissionRequest request, Authentication auth) {
        return service.postpone(id, request, actorId(auth));
    }

    // ── Frais des missions (RH) ───────────────────────────────────────────────

    @GetMapping("/expenses")
    @PreAuthorize("hasAuthority('RH_MANAGE_MISSION_BILLETERIE')")
    public List<MissionDto> expenses(@RequestParam(required = false) List<Long> paysId) {
        return expenseService.listEligible(paysId);
    }

    @PutMapping("/{id}/expenses")
    @PreAuthorize("hasAuthority('RH_MANAGE_MISSION_BILLETERIE')")
    public MissionDto saveExpenses(@PathVariable Long id, @Valid @RequestBody SaveMissionExpensesRequest request,
                                   Authentication auth) {
        return expenseService.save(id, request, actorId(auth));
    }

    @PostMapping("/{id}/expenses/submit")
    @PreAuthorize("hasAuthority('RH_MANAGE_MISSION_BILLETERIE')")
    public MissionDto submitExpenses(@PathVariable Long id, Authentication auth) {
        return expenseService.submit(id, actorId(auth));
    }

    @PostMapping(value = "/{id}/expenses/lines/{lineId}/attachment", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('RH_MANAGE_MISSION_BILLETERIE')")
    public MissionDto uploadAttachment(@PathVariable Long id, @PathVariable Long lineId,
                                       @RequestPart("file") MultipartFile file, Authentication auth) {
        return expenseService.uploadAttachment(id, lineId, file, actorId(auth));
    }

    @GetMapping("/{id}/expenses/lines/{lineId}/attachment")
    @PreAuthorize("hasAnyAuthority('RH_MANAGE_MISSION_BILLETERIE','FACT_APPROVE_MISSION_COST')")
    public ResponseEntity<byte[]> downloadAttachment(@PathVariable Long id, @PathVariable Long lineId) {
        MissionAttachmentStore.Payload p = expenseService.downloadAttachment(id, lineId);
        MediaType type;
        try {
            type = p.contentType() == null ? MediaType.APPLICATION_OCTET_STREAM : MediaType.parseMediaType(p.contentType());
        } catch (Exception e) {
            type = MediaType.APPLICATION_OCTET_STREAM;
        }
        String name = p.name() == null ? "justificatif" : p.name();
        return ResponseEntity.ok()
                .contentType(type)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.inline().filename(name, StandardCharsets.UTF_8).build().toString())
                .body(p.bytes());
    }

    // ── Finance ───────────────────────────────────────────────────────────────

    @GetMapping("/pending-finance")
    @PreAuthorize("hasAuthority('FACT_APPROVE_MISSION_COST')")
    public List<MissionDto> pendingFinance(@RequestParam(required = false) List<Long> paysId) {
        return expenseService.financeQueue(paysId);
    }

    @PostMapping("/{id}/finance-approve")
    @PreAuthorize("hasAuthority('FACT_APPROVE_MISSION_COST')")
    public MissionDto financeApprove(@PathVariable Long id, @Valid @RequestBody(required = false) MissionDecisionRequest request,
                                     Authentication auth) {
        return expenseService.financeApprove(id, request == null ? null : request.getNotes(), actorId(auth));
    }

    @PostMapping("/{id}/finance-reject")
    @PreAuthorize("hasAuthority('FACT_APPROVE_MISSION_COST')")
    public MissionDto financeReject(@PathVariable Long id, @Valid @RequestBody MissionDecisionRequest request,
                                    Authentication auth) {
        return expenseService.financeReject(id, request.getNotes(), actorId(auth));
    }

    // ── Collaborateur — Self-Service (lecture seule) ──────────────────────────

    /** The caller's own VALIDATED / COMPLETED missions. No permission: see the class javadoc. */
    @GetMapping("/my")
    public List<MissionDto> my(Authentication auth) {
        return service.listMine(actorId(auth));
    }

    /** The shell's home calendar feed — validated / completed missions overlapping [from, to]. */
    @GetMapping("/my/calendar")
    public List<MissionCalendarEventDto> myCalendar(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            Authentication auth) {
        return service.myCalendar(actorId(auth), from, to);
    }

    @GetMapping("/my/{id}")
    public MissionDto myDetail(@PathVariable Long id, Authentication auth) {
        return service.getForEmployee(id, actorId(auth));
    }

    // ── Détail (déclaré en dernier) ─────────────────────────────────────────────

    /** Detail: RH within their perimeter, the expense desk and finance within their country scope. */
    @GetMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('RH_CREATE_MISSION','RH_VIEW_MISSIONS','RH_VIEW_ALL_MISSIONS','RH_MANAGE_MISSION_BILLETERIE','FACT_APPROVE_MISSION_COST')")
    public MissionDto detail(@PathVariable Long id, Authentication auth) {
        return service.getById(id, actorId(auth));
    }

    /**
     * The caller's user id, from the JWT subject — WITHOUT a fallback: the id decides whose
     * missions are listed and who decided, so a silent default would be an authorisation hole.
     */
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
