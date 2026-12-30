package com.daf360.rh.controller;

import com.daf360.rh.domain.Teletravail;
import jakarta.servlet.http.HttpServletRequest;
import com.daf360.rh.dto.leave.LeaveWithdrawRequest;
import com.daf360.rh.export.XlsxExport;
import org.springframework.http.ResponseEntity;
import com.daf360.rh.dto.teletravail.TeletravailCreate;
import com.daf360.rh.dto.teletravail.TeletravailDecision;
import com.daf360.rh.dto.teletravail.TeletravailDto;
import com.daf360.rh.dto.teletravail.TeletravailQuotaDto;
import com.daf360.rh.dto.teletravail.TeletravailRulesDto;
import com.daf360.rh.mapper.TeletravailMapper;
import com.daf360.rh.service.TeletravailRulesAdminService;
import com.daf360.rh.service.TeletravailService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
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

/**
 * Télétravail — remote work, one day or half a day per request.
 *
 * PERMISSIONS ARE THE CONGÉ CODES, UNCHANGED — the timesheet gated télétravail on exactly the
 * same set (ADD_LEAVE, GET_LEAVES, RESPONSE_LEAVE, DELETE_LEAVE, SETTLE_LEAVES,
 * GET_EMPLOYEES_LEAVES, GET_GLOBAL_LEAVES), so nobody needs a grant and nobody gains a right.
 * Same reasoning as {@link AutorisationController}.
 *
 * The timesheet's two `headers` endpoints had NO authority check at all; every endpoint here
 * has one.
 */
@RestController
@RequestMapping("/api/hr/teletravail")
@RequiredArgsConstructor
public class TeletravailController {

    private final TeletravailService service;
    private final TeletravailMapper mapper;
    private final com.daf360.rh.export.AbsenceExportBalances exportBalances;
    private final TeletravailRulesAdminService rulesAdmin;

    /** Sortable columns, as an allow-list — the value reaches a JPA Sort. */
    private static final Set<String> SORTABLE = Set.of(
            "dateTeletravail", "category", "jours", "etatDemande", "createdAt", "dateValidation");

    // ═══ The form ════════════════════════════════════════════════════════════

    /** The rules in force for this employee, their balance, and the usage around a day. */
    @GetMapping("/quota")
    @PreAuthorize("hasAuthority('ADD_LEAVE') or hasAuthority('GET_LEAVES')")
    public TeletravailQuotaDto quota(@RequestParam(required = false)
                                     @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                                     Authentication auth) {
        return service.quotaOf(actorId(auth), date);
    }

    /** The caller's committed days from today — the form greys out the full ones. */
    @GetMapping("/committed")
    @PreAuthorize("hasAuthority('ADD_LEAVE') or hasAuthority('GET_LEAVES')")
    public List<Map<String, Object>> committed(Authentication auth) {
        return service.committedFrom(actorId(auth), LocalDate.now());
    }

    @PostMapping
    @PreAuthorize("hasAuthority('ADD_LEAVE')")
    @ResponseStatus(HttpStatus.CREATED)
    public TeletravailDto create(@Valid @RequestBody TeletravailCreate dto,
                                 @RequestParam(defaultValue = "fr") String lang,
                                 Authentication auth) {
        return mapper.toDto(service.create(dto, actorId(auth)), lang);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('ADD_LEAVE') or hasAuthority('SETTLE_LEAVES')")
    public TeletravailDto update(@PathVariable Long id,
                                 @Valid @RequestBody TeletravailCreate dto,
                                 @RequestParam(defaultValue = "fr") String lang,
                                 Authentication auth) {
        return mapper.toDto(service.update(id, dto, actorId(auth), canSettle(auth)), lang);
    }

    @PutMapping("/{id}/withdraw")
    @PreAuthorize("hasAuthority('ADD_LEAVE')")
    public TeletravailDto withdraw(@PathVariable Long id,
                                   @Valid @RequestBody LeaveWithdrawRequest body,
                                   @RequestParam(defaultValue = "fr") String lang,
                                   Authentication auth) {
        return mapper.toDto(service.withdraw(id, body.getMotif(), actorId(auth)), lang);
    }

    // ═══ Deciding ════════════════════════════════════════════════════════════

    @PutMapping("/{id}/decision")
    @PreAuthorize("hasAuthority('RESPONSE_LEAVE')")
    public TeletravailDto decide(@PathVariable Long id,
                                 @Valid @RequestBody TeletravailDecision body,
                                 @RequestParam(defaultValue = "fr") String lang,
                                 Authentication auth) {
        return mapper.toDto(service.decide(id, body, actorId(auth), canSettle(auth)), lang);
    }

    @PutMapping("/{id}/archive")
    @PreAuthorize("hasAuthority('DELETE_LEAVE')")
    public TeletravailDto archive(@PathVariable Long id,
                                  @RequestParam(defaultValue = "fr") String lang,
                                  Authentication auth) {
        return mapper.toDto(service.archive(id, actorId(auth)), lang);
    }

    // ═══ Régularisation ══════════════════════════════════════════════════════

    @PostMapping("/settle/{collaborateurId}")
    @PreAuthorize("hasAuthority('SETTLE_LEAVES')")
    @ResponseStatus(HttpStatus.CREATED)
    public TeletravailDto settle(@PathVariable Long collaborateurId,
                                 @Valid @RequestBody TeletravailCreate dto,
                                 @RequestParam(defaultValue = "fr") String lang,
                                 Authentication auth) {
        return mapper.toDto(service.settle(dto, collaborateurId, actorId(auth)), lang);
    }

    // ═══ The four queues ═════════════════════════════════════════════════════

    @GetMapping("/mine")
    @PreAuthorize("hasAuthority('ADD_LEAVE') or hasAuthority('GET_LEAVES')")
    public Map<String, Object> mine(HttpServletRequest request,   // etat : un ou plusieurs (paramètres répétés, MultiValueParams)
                                    @RequestParam(required = false) String search,
                                    @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "10") int size,
                                    @RequestParam(required = false) String sort,
                                    @RequestParam(required = false) String dir,
                                    @RequestParam(defaultValue = "fr") String lang,
                                    Authentication auth) {
        return envelope(service.mine(actorId(auth), etats(request), search, PageRequest.of(page, size, sortOf(sort, dir))), lang);
    }

    /** Review RH-043: the queue is for deciding — same code as PUT /{id}/decision (GET_LEAVES dropped). */
    @GetMapping("/queue")
    @PreAuthorize("hasAuthority('RESPONSE_LEAVE')")
    public Map<String, Object> queue(HttpServletRequest request,   // etat : un ou plusieurs (paramètres répétés, MultiValueParams)
                                     @RequestParam(required = false) String search,  // nom du collaborateur ou motif
                                     @RequestParam(defaultValue = "0") int page,
                                     @RequestParam(defaultValue = "10") int size,
                                     @RequestParam(required = false) String sort,
                                     @RequestParam(required = false) String dir,
                                     @RequestParam(defaultValue = "fr") String lang,
                                     Authentication auth) {
        return envelope(service.managerQueue(actorId(auth), etats(request), search,
                PageRequest.of(page, size, sortOf(sort, dir))), lang);
    }

    @GetMapping("/team")
    @PreAuthorize("hasAuthority('GET_EMPLOYEES_LEAVES')")
    public Map<String, Object> team(HttpServletRequest request,   // etat : un ou plusieurs (paramètres répétés, MultiValueParams)
                                    @RequestParam(required = false) String search,  // nom du collaborateur ou motif
                                    @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "10") int size,
                                    @RequestParam(required = false) String sort,
                                    @RequestParam(required = false) String dir,
                                    @RequestParam(defaultValue = "fr") String lang,
                                    Authentication auth) {
        return envelope(service.team(actorId(auth), etats(request), search,
                PageRequest.of(page, size, sortOf(sort, dir))), lang);
    }

    @GetMapping("/global")
    @PreAuthorize("hasAuthority('GET_GLOBAL_LEAVES')")
    public Map<String, Object> global(HttpServletRequest request,   // etat : un ou plusieurs (paramètres répétés, MultiValueParams)
                                      @RequestParam(required = false) String search,  // nom du collaborateur ou motif
                                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                      @RequestParam(defaultValue = "0") int page,
                                      @RequestParam(defaultValue = "10") int size,
                                      @RequestParam(required = false) String sort,
                                      @RequestParam(required = false) String dir,
                                      @RequestParam(defaultValue = "fr") String lang,
                                      @RequestParam(required = false) List<Long> paysId) {   // drapeaux de la navbar : 179,64
        return envelope(service.global(paysId, etats(request), from, to, search, PageRequest.of(page, size, sortOf(sort, dir))), lang);
    }

    /** The global list as an Excel file — same filters and scope, unpaged up to MAX_ROWS. */
    @GetMapping("/global/export")
    @PreAuthorize("hasAuthority('GET_GLOBAL_LEAVES')")
    public ResponseEntity<byte[]> exportGlobal(HttpServletRequest request,   // etat : un ou plusieurs (paramètres répétés, MultiValueParams)
                                               @RequestParam(required = false) String search,  // nom du collaborateur ou motif
                                               @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                               @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                               @RequestParam(required = false) String sort,
                                               @RequestParam(required = false) String dir,
                                               @RequestParam(defaultValue = "fr") String lang,
                                               @RequestParam(required = false) List<Long> paysId) {   // drapeaux de la navbar : 179,64
        List<TeletravailDto> rows = mapper.toDtos(service.global(paysId, etats(request), from, to, search,
                PageRequest.of(0, XlsxExport.MAX_ROWS, sortOf(sort, dir))).getContent(), lang);
        boolean fr = !"en".equalsIgnoreCase(lang);
        // Les trois soldes (congé, autorisation, télétravail) et leur consommation de l'année, dans
        // les trois exports, par collaborateur (2026-12-30).
        var figures = exportBalances.all(rows.stream().map(TeletravailDto::getCollaborateurId).toList());
        return XlsxExport.response("teletravail.xlsx", fr ? "Télétravail" : "Remote work",
                com.daf360.rh.export.AbsenceExportBalances.withBalancesHeaders(fr,
                fr ? List.of("Matricule", "Collaborateur", "Date", "Durée", "Jours", "État", "Responsable",
                             "Décidé le", "Décidé par", "Motif", "Motif de refus", "Motif d'annulation", "Saisi par")
                   : List.of("Employee ID", "Employee", "Date", "Duration", "Days", "State", "Manager",
                             "Decided on", "Decided by", "Reason", "Rejection reason", "Cancellation reason", "Filed by")),
                rows.stream().map(d -> {
                    var cells = new java.util.ArrayList<Object>(java.util.Arrays.<Object>asList(
                        d.getCollaborateurMatricule(), d.getCollaborateurNom(), d.getDateTeletravail(), d.getCategoryLabel(), d.getJours(),
                        XlsxExport.stateLabel(d.getEtatDemande(), lang), d.getResponsableNom(),
                        d.getDateValidation(), d.getDecidedByNom(), d.getReason(), d.getMotifRefus(),
                        d.getMotifAnnulation(), d.getCreatedByNom()));
                    cells.addAll(com.daf360.rh.export.AbsenceExportBalances.cells(figures.get(d.getCollaborateurId()), fr));
                    return (List<Object>) cells;
                }).toList());
    }

    /**
     * The four KPI figures of a queue. Each scope demands the code of the list it counts
     * (permissions review): « mine » stays open to any signed-in user — it only counts the
     * caller's own requests.
     */
    @GetMapping("/counts")
    @PreAuthorize("isAuthenticated()")
    public Map<String, Long> counts(@RequestParam(defaultValue = "mine") String scope, @RequestParam(required = false) List<Long> paysId, Authentication auth) {
        switch (scope) {
            case "manager" -> requireAuthority(auth, "RESPONSE_LEAVE");      // RH-043, as GET /queue
            case "team"    -> requireAuthority(auth, "GET_EMPLOYEES_LEAVES"); // RH-045, as GET /team
            case "global"  -> requireAuthority(auth, "GET_GLOBAL_LEAVES");    // RH-046, as GET /global
            default -> { }
        }
        return service.counts(actorId(auth), scope, paysId);
    }

    // ═══ Administration — the per-entity rules ═══════════════════════════════

    @GetMapping("/admin/rules")
    @PreAuthorize("hasAuthority('ADMIN_REGIMES')")   // review RH-050: ADMIN_LISTS, GET_PAYS removed
    public List<TeletravailRulesDto> rules() {
        return rulesAdmin.list();
    }

    @PutMapping("/admin/rules/{paysId}")
    @PreAuthorize("hasAuthority('ADMIN_REGIMES')")   // review RH-050: ADMIN_LISTS removed
    public TeletravailRulesDto updateRules(@PathVariable Long paysId,
                                           @RequestBody TeletravailRulesDto body,
                                           Authentication auth) {
        return rulesAdmin.update(paysId, body, actorId(auth));
    }

    // ═══ Plumbing ════════════════════════════════════════════════════════════

    private static Sort sortOf(String key, String dir) {
        // « etat » = the État column of the list (its badge): the stored etatDemande. Unknown to
        // SORTABLE, it used to fall back to the date order while the header showed an arrow.
        String k = "etat".equals(key) ? "etatDemande" : key;
        String field = (k != null && SORTABLE.contains(k)) ? k : "dateTeletravail";
        return Sort.by("asc".equalsIgnoreCase(dir) ? Sort.Direction.ASC : Sort.Direction.DESC, field);
    }

    private Map<String, Object> envelope(Page<Teletravail> rows, String lang) {
        return Map.of(
                "content", mapper.toDtos(rows.getContent(), lang),
                "page", rows.getNumber(),
                "size", rows.getSize(),
                "totalElements", rows.getTotalElements(),
                "totalPages", rows.getTotalPages());
    }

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

    private static void requireAuthority(Authentication auth, String code) {
        boolean held = auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> code.equals(a.getAuthority()));
        if (!held) throw new AccessDeniedException("Permission " + code + " requise");
    }

    private boolean canSettle(Authentication auth) {
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "SETTLE_LEAVES".equals(a.getAuthority()));
    }
}
