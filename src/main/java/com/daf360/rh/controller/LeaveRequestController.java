package com.daf360.rh.controller;

import com.daf360.rh.domain.LeaveRequest;
import com.daf360.rh.dto.leave.*;
import com.daf360.rh.export.AbsenceExportBalances;
import com.daf360.rh.export.XlsxExport;
import com.daf360.rh.mapper.LeaveRequestMapper;
import com.daf360.rh.service.LeaveRequestService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.daf360.rh.controller.MultiValueParams.etats;
import static com.daf360.rh.controller.MultiValueParams.multi;

/**
 * Congés, for every desk that touches them.
 *
 * ROUTING: mounted under /api/hr, which the shell's nginx already proxies to rh-backend.
 * The timesheet served these from /authorized/absence on its own backend and needed its own
 * proxy rule; this needs none.
 *
 * PERMISSIONS: the timesheet's codes are carried across unchanged and enforced with
 * hasAuthority, which is what the newest rh modules use and what the portal already mints
 * into the token. Nine of the fourteen are new to RH's catalogue and are seeded by
 * V105__leave_permissions.sql; the other five (ADD_LEAVE, GET_LEAVES, RESPONSE_LEAVE,
 * SETTLE_LEAVES, GET_GLOBAL_LEAVES) were already there.
 *
 * SETTLE_LEAVES IS THE OVERRIDE. It appears throughout as `canSettle`, and it is what lets
 * HR edit a decided request, decide one they are not the responsable for, and create a
 * request on someone else's behalf. Every endpoint that honours it reads it from the token
 * rather than taking it as a parameter.
 */
@RestController
@RequestMapping("/api/hr/leave")
@RequiredArgsConstructor
public class LeaveRequestController {

    private final LeaveRequestService service;
    private final LeaveRequestMapper mapper;
    private final AbsenceExportBalances exportBalances;

    // ═══ The request form ════════════════════════════════════════════════════

    /**
     * Everything the self-service modal needs: balances, the type and category options, the
     * approver list and the ranges already taken. One call, because the form cannot render
     * usefully without all five.
     */
    @GetMapping("/headers")
    @PreAuthorize("hasAuthority('ADD_LEAVE') or hasAuthority('GET_LEAVES')")
    public LeaveHeadersDto headers(@RequestParam(defaultValue = "fr") String lang, Authentication auth) {
        return service.headers(actorId(auth), lang);
    }

    /** Just the balances — for the self-service card, which shows them without opening the form. */
    @GetMapping("/balances")
    @PreAuthorize("hasAuthority('ADD_LEAVE') or hasAuthority('GET_LEAVES')")
    public LeaveBalancesDto balances(Authentication auth) {
        return service.balancesOf(actorId(auth));
    }

    @GetMapping("/blocking-dates")
    @PreAuthorize("hasAuthority('ADD_LEAVE') or hasAuthority('GET_LEAVES')")
    public List<LeaveBlockingRangeDto> blockingDates(Authentication auth) {
        return service.blockingRanges(actorId(auth));
    }

    /**
     * The caller's own leave overlapping a window — the shell's home calendar.
     *
     * NOT permission-gated, deliberately, and for the same reason as the missions calendar
     * feed next to it: it answers for the caller only, and every employee may see their own
     * leave on their own calendar. Requiring GET_LEAVES here would blank the calendar for
     * anyone who can request leave but not read a queue, which is most of the company.
     */
    @GetMapping("/my/calendar")
    public List<LeaveCalendarEventDto> myCalendar(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "fr") String lang,
            Authentication auth) {
        return service.myCalendar(actorId(auth), from, to, lang);
    }

    /**
     * The selectable type catalogue, for filter dropdowns on the RH screens.
     *
     * Separate from /headers, which resolves per-employee approvers and balances and is
     * therefore about one person. A filter only needs codes and labels.
     */
    @GetMapping("/types")
    // Every code of the module (review RH-032/033/036): a catalogue of labels, nothing personal —
    // a RESPONSE_LEAVE, GET_EMPLOYEES_LEAVES or SETTLE_LEAVES screen had an empty « Type » filter.
    @PreAuthorize("hasAnyAuthority('GET_LEAVES', 'RESPONSE_LEAVE', 'GET_EMPLOYEES_LEAVES', "
            + "'GET_GLOBAL_LEAVES', 'SETTLE_LEAVES')")
    public List<LeaveOptionDto> types(@RequestParam(defaultValue = "fr") String lang) {
        return service.typeCatalogue(lang);
    }

    // ═══ Justificatif ════════════════════════════════════════════════════════

    /**
     * Attaches the supporting document to a request.
     *
     * A SEPARATE CALL rather than a multipart create, and that is a deliberate trade.
     * Making POST / multipart would have made request+file atomic, but it would also have
     * rewritten the one endpoint every employee already uses, for a file only some types
     * need. Two calls mean a request can exist for a moment with its file still uploading —
     * which is why `validateTypeRules` still refuses a request that claims no justificatif
     * for a type that demands one, and why the form uploads before it reports success.
     *
     * Gated like the create it follows: an employee may attach to their own request,
     * SETTLE_LEAVES may attach to anyone's. Ownership itself is checked in the service.
     */
    @PostMapping(value = "/{id}/justification", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('ADD_LEAVE') or hasAuthority('SETTLE_LEAVES')")
    public LeaveRequestDto attachJustification(@PathVariable Long id,
                                               @RequestParam("file") MultipartFile file,
                                               @RequestParam(defaultValue = "fr") String lang,
                                               Authentication auth) throws java.io.IOException {
        return mapper.toDto(service.attachJustification(id, file, auth), lang);
    }

    /**
     * Streams the attached document.
     *
     * Readable by anyone who may read the request itself — an approver has to be able to open
     * the certificate they are being asked to trust. 404 when nothing is attached, including
     * when the document was since deleted: "there is no file" is the honest answer, and a 500
     * would suggest the request itself is broken.
     *
     * PER REQUEST (review RH-032): the codes only open the endpoint; the service then requires
     * the owner, one of its approvers, a manager of the employee's team, or GET_GLOBAL_LEAVES |
     * SETTLE_LEAVES inside the caller's countries ({@code LeaveAccessGuard#requireCanRead}) —
     * any employee could download any certificate by changing the id.
     *
     * `inline` with an RFC 5987 filename, the same as the employee-document download, so a
     * PDF or an image opens in the browser and accented names survive.
     */
    @GetMapping("/{id}/justification")
    @PreAuthorize("hasAnyAuthority('GET_LEAVES', 'RESPONSE_LEAVE', 'GET_EMPLOYEES_LEAVES', "
            + "'GET_GLOBAL_LEAVES', 'SETTLE_LEAVES')")
    public ResponseEntity<Resource> downloadJustification(@PathVariable Long id, Authentication auth) {
        return service.justification(id, actorId(auth))
                .map(payload -> {
                    String encoded = java.net.URLEncoder
                            .encode(payload.fileName(), java.nio.charset.StandardCharsets.UTF_8)
                            .replace("+", "%20");
                    return ResponseEntity.ok()
                            .header(HttpHeaders.CONTENT_TYPE, payload.contentType())
                            .header(HttpHeaders.CONTENT_DISPOSITION,
                                    "inline; filename*=UTF-8''" + encoded)
                            .body(payload.resource());
                })
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * The catalogue's decision-relevant rules: which balance each type draws on.
     *
     * Deliberately NOT on the admin controller. Which allowance a congé costs is what an
     * approver is deciding about, so gating it on CREATE_ABSENCE_TYPE would hide it from
     * everyone who actually needs it. What stays administrative is the rest of the
     * configuration — who may approve, what is hidden from managers, the day caps.
     */
    @GetMapping("/type-rules")
    @PreAuthorize("hasAuthority('GET_LEAVES') or hasAuthority('RESPONSE_LEAVE') "
            + "or hasAuthority('GET_GLOBAL_LEAVES')")
    public List<Map<String, Object>> typeRules() {
        return service.typeBalanceFields();
    }

    // ═══ The employee's own ══════════════════════════════════════════════════

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ADD_LEAVE')")
    public LeaveRequestDto create(@Valid @RequestBody LeaveRequestCreate body,
                                  @RequestParam(defaultValue = "fr") String lang,
                                  Authentication auth) {
        return mapper.toDto(service.create(body, actorId(auth)), lang);
    }

    @GetMapping("/mine")
    @PreAuthorize("hasAuthority('GET_LEAVES')")
    public Map<String, Object> mine(@RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "10") int size,
                                    @RequestParam(defaultValue = "fr") String lang,
                                    Authentication auth) {
        Page<LeaveRequest> rows = service.myRequests(actorId(auth), PageRequest.of(page, size));
        return pageResponse(rows, lang);
    }

    /** Header tiles: how many of the caller's requests sit in each state. */
    @GetMapping("/mine/counts")
    @PreAuthorize("hasAuthority('GET_LEAVES')")
    public Map<String, Long> myCounts(Authentication auth) {
        return service.stateCounts(actorId(auth));
    }

    /**
     * Edit. The service decides whether the caller may: their own pending request, or
     * anything at all with SETTLE_LEAVES.
     */
    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('ADD_LEAVE') or hasAuthority('SETTLE_LEAVES')")
    public LeaveRequestDto update(@PathVariable Long id,
                                  @Valid @RequestBody LeaveRequestCreate body,
                                  @RequestParam(defaultValue = "fr") String lang,
                                  Authentication auth) {
        return mapper.toDto(service.update(id, body, actorId(auth), canSettle(auth)), lang);
    }

    // ═══ The manager's queue ═════════════════════════════════════════════════

    // GET_LEAVES | RESPONSE_LEAVE, as the screen and /api/hr/autorisations/queue (review RH-032):
    // a RESPONSE_LEAVE-only role opened the page and got a 403. The rows stay the caller's own.
    @GetMapping("/queue")
    @PreAuthorize("hasAuthority('GET_LEAVES') or hasAuthority('RESPONSE_LEAVE')")
    public Map<String, Object> queue(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                     @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                     @RequestParam(required = false) Long collaborateurId,
                                     @RequestParam(required = false) String search,
                                     @RequestParam(required = false) String sort,
                                     @RequestParam(defaultValue = "desc") String dir,
                                     @RequestParam(defaultValue = "0") int page,
                                     @RequestParam(defaultValue = "10") int size,
                                     @RequestParam(defaultValue = "fr") String lang,
                                     Authentication auth,
                                     // etat et type : une ou plusieurs valeurs (paramètres répétés, voir MultiValueParams).
                                     HttpServletRequest request) {
        Page<LeaveRequest> rows = service.managerQueue(
                actorId(auth), etats(request), from, to, collaborateurId, multi(request, "type"), search,
                PageRequest.of(page, size, sortOf(sort, dir, "createdAt")));
        return pageResponse(rows, lang);
    }

    /** KPI counts for the queue — the whole queue, not the page the table is showing. */
    @GetMapping("/queue/counts")
    @PreAuthorize("hasAuthority('GET_LEAVES') or hasAuthority('RESPONSE_LEAVE')")
    public Map<String, Long> queueCounts(Authentication auth) {
        return service.queueCounts(actorId(auth));
    }

    @PutMapping("/{id}/decision")
    @PreAuthorize("hasAuthority('RESPONSE_LEAVE')")
    public LeaveRequestDto decide(@PathVariable Long id,
                                  @Valid @RequestBody LeaveDecisionRequest body,
                                  @RequestParam(defaultValue = "fr") String lang,
                                  Authentication auth) {
        return mapper.toDto(service.decide(id, body, actorId(auth), canSettle(auth)), lang);
    }

    /**
     * Approve the whole queue under the same filters the manager is looking at.
     *
     * Returns 200 with a per-row failure list rather than failing the call: partial success
     * is the expected outcome, not an error.
     */
    @PutMapping("/bulk-approve")
    @PreAuthorize("hasAuthority('BULK_APPROVE_LEAVES')")
    public BulkApproveResultDto bulkApprove(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                            @RequestParam(required = false) Long collaborateurId,
                                            @RequestParam(required = false) String search,
                                            @RequestParam(required = false) List<Long> ids,
                                            Authentication auth,
                                            // type : un ou plusieurs (paramètres répétés), comme la file.
                                            HttpServletRequest request) {
        return service.bulkApprove(actorId(auth), from, to, collaborateurId, multi(request, "type"), search,
                ids, canSettle(auth));
    }

    // ═══ Team and country ════════════════════════════════════════════════════

    @GetMapping("/team")
    @PreAuthorize("hasAuthority('GET_EMPLOYEES_LEAVES')")
    public Map<String, Object> team(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                    @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                    @RequestParam(required = false) Long collaborateurId,
                                    @RequestParam(required = false) String search,
                                    @RequestParam(required = false) String sort,
                                    @RequestParam(defaultValue = "desc") String dir,
                                    @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "10") int size,
                                    @RequestParam(defaultValue = "fr") String lang,
                                    Authentication auth,
                                    // etat et type : paramètres répétés (MultiValueParams).
                                    HttpServletRequest request) {
        Page<LeaveRequest> rows = service.teamHistory(actorId(auth), etats(request), multi(request, "type"), from, to,
                collaborateurId, search, PageRequest.of(page, size, sortOf(sort, dir, "dateDebut")));
        return pageResponse(rows, lang);
    }

    @GetMapping("/team/counts")
    @PreAuthorize("hasAuthority('GET_EMPLOYEES_LEAVES')")
    public Map<String, Long> teamCounts(Authentication auth) {
        return service.teamCounts(actorId(auth));
    }

    @GetMapping("/global")
    @PreAuthorize("hasAuthority('GET_GLOBAL_LEAVES')")
    public Map<String, Object> global(@RequestParam(required = false) List<Long> paysId,   // drapeaux de la navbar : 179,64
                                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                      @RequestParam(required = false) Long collaborateurId,
                                      @RequestParam(required = false) String search,
                                      @RequestParam(required = false) String sort,
                                      @RequestParam(defaultValue = "desc") String dir,
                                      @RequestParam(defaultValue = "0") int page,
                                      @RequestParam(defaultValue = "20") int size,
                                      @RequestParam(defaultValue = "fr") String lang,
                                      // etat et type : paramètres répétés (MultiValueParams).
                                      HttpServletRequest request) {
        Page<LeaveRequest> rows = service.global(paysId, etats(request), multi(request, "type"), from, to, collaborateurId,
                search, PageRequest.of(page, size, sortOf(sort, dir, "dateDebut")));
        return pageResponse(rows, lang);
    }

    /**
     * The global list as an Excel file — same filters, same role pays scope (it is the same
     * service call), unpaged up to {@link XlsxExport#MAX_ROWS}. Replaces the timesheet's
     * congé export, which left with that module.
     */
    @GetMapping("/global/export")
    @PreAuthorize("hasAuthority('GET_GLOBAL_LEAVES')")
    public ResponseEntity<byte[]> exportGlobal(@RequestParam(required = false) List<Long> paysId,
                                               @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                               @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                               @RequestParam(required = false) Long collaborateurId,
                                               @RequestParam(required = false) String search,
                                               @RequestParam(required = false) String sort,
                                               @RequestParam(defaultValue = "desc") String dir,
                                               @RequestParam(defaultValue = "fr") String lang,
                                               // Mêmes filtres que la liste : etat et type répétés.
                                               HttpServletRequest request) {
        List<LeaveRequestDto> rows = mapper.toDtos(service.global(paysId, etats(request), multi(request, "type"), from, to, collaborateurId,
                search, PageRequest.of(0, XlsxExport.MAX_ROWS, sortOf(sort, dir, "dateDebut"))).getContent(), lang);
        boolean fr = !"en".equalsIgnoreCase(lang);
        // Les trois soldes (congé, autorisation, télétravail) et leur consommation de l'année, dans
        // les trois exports, par collaborateur (2026-12-30).
        var figures = exportBalances.all(rows.stream().map(LeaveRequestDto::collaborateurId).toList());
        return XlsxExport.response("conges.xlsx", fr ? "Congés" : "Leave",
                AbsenceExportBalances.withBalancesHeaders(fr,
                fr ? List.of("Matricule", "Collaborateur", "Type", "Catégorie", "Début", "Fin", "Jours", "État",
                             "Responsable", "Décidé le", "Décidé par", "Motif de refus", "Motif d'annulation", "Saisi par")
                   : List.of("Employee ID", "Employee", "Type", "Category", "Start", "End", "Days", "State",
                             "Manager", "Decided on", "Decided by", "Rejection reason", "Cancellation reason", "Filed by")),
                rows.stream().map(d -> {
                    var cells = new java.util.ArrayList<Object>(java.util.Arrays.<Object>asList(
                        d.collaborateurMatricule(), d.collaborateurName(), d.typeLabel(), d.categoryLabel(), d.dateDebut(), d.dateFin(),
                        d.totalJours(), XlsxExport.stateLabel(d.etatDemande(), lang), d.responsableName(),
                        d.dateValidation(), d.decidedByName(), d.motifRefus(), d.motifAnnulation(),
                        d.createdByName()));
                    cells.addAll(AbsenceExportBalances.cells(figures.get(d.collaborateurId()), fr));
                    return (List<Object>) cells;
                }).toList());
    }

    @GetMapping("/global/counts")
    @PreAuthorize("hasAuthority('GET_GLOBAL_LEAVES')")
    public Map<String, Long> globalCounts(@RequestParam(required = false) List<Long> paysId) {
        return service.globalCounts(paysId);
    }

    // ═══ HR ══════════════════════════════════════════════════════════════════

    /**
     * Régularisation — HR creating a congé for someone else, in any state and on any date.
     * Separate from POST / precisely so that the employee's own endpoint cannot take a
     * collaborateurId.
     */
    @PostMapping("/settle/{collaborateurId}")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('SETTLE_LEAVES')")
    public LeaveRequestDto settle(@PathVariable Long collaborateurId,
                                  @Valid @RequestBody LeaveRequestCreate body,
                                  @RequestParam(defaultValue = "fr") String lang,
                                  Authentication auth) {
        return mapper.toDto(service.createForEmployee(body, collaborateurId, actorId(auth)), lang);
    }

    /**
     * The régularisations already filed.
     *
     * `mine` defaults to true: the screen opens on what this person did, not on an audit of
     * everyone. Same envelope and parameter names as the other paginated lists here.
     */
    @GetMapping("/settle")
    @PreAuthorize("hasAuthority('SETTLE_LEAVES')")
    public Map<String, Object> settled(@RequestParam(defaultValue = "true") boolean mine,
                                       // Drapeaux de la navbar : 179,64 (absent = tout le périmètre du rôle).
                                       @RequestParam(required = false) List<Long> paysId,
                                       @RequestParam(required = false) Long collaborateurId,
                                       @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                       @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                       @RequestParam(required = false) String search,
                                       @RequestParam(required = false) String sort,
                                       @RequestParam(defaultValue = "desc") String dir,
                                       @RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = "20") int size,
                                       @RequestParam(defaultValue = "fr") String lang,
                                       Authentication auth,
                                       // etat et type : paramètres répétés (MultiValueParams).
                                       HttpServletRequest request) {
        Page<LeaveRequest> rows = service.settled(actorId(auth), mine, paysId, etats(request), multi(request, "type"), collaborateurId,
                from, to, search, PageRequest.of(page, size, sortOf(sort, dir, "createdAt")));
        return pageResponse(rows, lang);
    }

    @GetMapping("/settle/counts")
    @PreAuthorize("hasAuthority('SETTLE_LEAVES')")
    public Map<String, Long> settledCounts(@RequestParam(defaultValue = "true") boolean mine,
                                           @RequestParam(required = false) List<Long> paysId,
                                           Authentication auth) {
        return service.settledCounts(actorId(auth), mine, paysId);
    }

    /**
     * Balances for someone else — the régularisation form needs them before it can judge, and
     * so does anyone about to approve a request.
     *
     * RESPONSE_LEAVE was added to the gate deliberately: approving debits this allowance, and
     * a manager who may take that decision but may not see the number it moves is being asked
     * to decide blind. It exposes three day-counts about one employee, to someone who already
     * holds the power to change them.
     *
     * PER EMPLOYEE (review RH-032): the codes no longer reach just anyone — an approver named on
     * one of this employee's congés, a manager of their team, or SETTLE_LEAVES inside the
     * caller's countries ({@code LeaveAccessGuard#requireCanReadBalances}).
     */
    @GetMapping("/balances/{collaborateurId}")
    @PreAuthorize("hasAuthority('SETTLE_LEAVES') or hasAuthority('GET_EMPLOYEES_LEAVES') "
            + "or hasAuthority('RESPONSE_LEAVE')")
    public LeaveBalancesDto balancesOf(@PathVariable Long collaborateurId, Authentication auth) {
        return service.balancesOf(collaborateurId, actorId(auth));
    }

    /**
     * /headers, but for the employee being régularisé rather than for the caller.
     *
     * The settle form asks the same five questions the self-service modal does — what may
     * this person take, how much is left, who signs it, what is already booked — only about
     * someone else. Reusing the same service call means the régularisation form cannot drift
     * from the employee's own form: a type capped at 5 days is capped in both.
     */
    @GetMapping("/headers/{collaborateurId}")
    @PreAuthorize("hasAuthority('SETTLE_LEAVES')")
    public LeaveHeadersDto headersOf(@PathVariable Long collaborateurId,
                                     @RequestParam(defaultValue = "fr") String lang) {
        // Balances and approvers of an employee of the caller's countries only (review RH-033).
        return service.headersForSettle(collaborateurId, lang);
    }

    /**
     * Archive. The only removal there is — a congé stays part of the employee's record even
     * once cancelled, and an approved one has its days refunded on the way out.
     */
    /**
     * The employee takes back their own request, while it is still pending.
     *
     * ADD_LEAVE, not DELETE_LEAVE: whoever may file may unfile. The service refuses anything
     * that is not the caller's own pending request, so the weaker code cannot reach further
     * than archive() below — which stays HR's power to remove any congé at all.
     */
    @PutMapping("/{id}/withdraw")
    @PreAuthorize("hasAuthority('ADD_LEAVE')")
    public LeaveRequestDto withdraw(@PathVariable Long id,
                                    @Valid @RequestBody LeaveWithdrawRequest body,
                                    @RequestParam(defaultValue = "fr") String lang,
                                    Authentication auth) {
        return mapper.toDto(service.withdraw(id, body.getMotif(), actorId(auth)), lang);
    }

    @PutMapping("/{id}/archive")
    @PreAuthorize("hasAuthority('DELETE_LEAVE')")
    public LeaveRequestDto archive(@PathVariable Long id,
                                   @RequestParam(defaultValue = "fr") String lang,
                                   Authentication auth) {
        return mapper.toDto(service.archive(id, actorId(auth)), lang);
    }

    // ═══ Helpers ═════════════════════════════════════════════════════════════

    /**
     * Turns the table's `sort`/`dir` into a Pageable Sort, against an ALLOW-LIST.
     *
     * The key arrives from the browser and goes into a JPQL ORDER BY, so it is matched against
     * the sortable columns rather than passed through: an unknown key would either throw at
     * query time or, worse, name a field the screen was never meant to order by. Anything
     * unrecognised silently falls back to the caller's default, which is the behaviour a user
     * expects from a sort they did not ask for.
     *
     * Only columns that ARE the stored value are listed. `typeLabel`, `collaborateurName` and
     * `createdByName` are resolved after the query — by the type catalogue and by a batched
     * name lookup — so sorting on them would order by a column the row does not have. The
     * frontend marks exactly these as sortable; the two lists must stay in step.
     */
    private static final Set<String> SORTABLE = Set.of(
            "createdAt", "dateDebut", "dateFin", "totalJours", "etatDemande", "type", "dateValidation");

    /**
     * Column keys of the congés tables (conges-table-section) that name a DISPLAYED cell, mapped
     * to the stored value they show: « Période » is the start date, « État » the state badge.
     * Without them a header click put the arrow on the column but the server, not knowing the
     * key, silently kept the default order.
     */
    private static final Map<String, String> SORT_ALIASES = Map.of(
            "periode", "dateDebut",
            "etatBadge", "etatDemande");

    private static Sort sortOf(String key, String dir, String fallback) {
        String k = key != null ? SORT_ALIASES.getOrDefault(key, key) : null;
        String field = (k != null && SORTABLE.contains(k)) ? k : fallback;
        Sort.Direction direction = "asc".equalsIgnoreCase(dir) ? Sort.Direction.ASC : Sort.Direction.DESC;
        return Sort.by(direction, field);
    }

    /** Same envelope every paginated rh endpoint returns. */
    private Map<String, Object> pageResponse(Page<LeaveRequest> rows, String lang) {
        return Map.of(
                "content", mapper.toDtos(rows.getContent(), lang),
                "page", rows.getNumber(),
                "size", rows.getSize(),
                "totalElements", rows.getTotalElements(),
                "totalPages", rows.getTotalPages());
    }

    /**
     * The principal is the user id as a string — see JwtAuthFilter, and MissionController,
     * which resolves it the same way.
     */
    private Long actorId(Authentication auth) {
        if (auth == null || auth.getPrincipal() == null) {
            throw new AccessDeniedException("Utilisateur non authentifié");
        }
        try {
            return Long.valueOf(auth.getPrincipal().toString());
        } catch (NumberFormatException e) {
            throw new AccessDeniedException("Identité utilisateur illisible");
        }
    }

    /** Read from the token rather than trusted from a parameter. */
    private boolean canSettle(Authentication auth) {
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "SETTLE_LEAVES".equals(a.getAuthority()));
    }
}
