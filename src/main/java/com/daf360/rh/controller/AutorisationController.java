package com.daf360.rh.controller;

import com.daf360.rh.domain.Autorisation;
import jakarta.servlet.http.HttpServletRequest;
import com.daf360.rh.dto.autorisation.AutorisationCreate;
import com.daf360.rh.dto.autorisation.AutorisationDecision;
import com.daf360.rh.dto.autorisation.AutorisationDto;
import com.daf360.rh.dto.autorisation.AutorisationQuotaDto;
import com.daf360.rh.dto.autorisation.AutorisationRulesDto;
import com.daf360.rh.dto.leave.LeaveWithdrawRequest;
import com.daf360.rh.export.XlsxExport;
import org.springframework.http.ResponseEntity;
import com.daf360.rh.mapper.AutorisationMapper;
import com.daf360.rh.service.AutorisationRulesAdminService;
import com.daf360.rh.service.AutorisationService;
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
 * Autorisations — short paid absences, in minutes.
 *
 * PERMISSIONS ARE THE CONGÉ CODES, UNCHANGED. The timesheet gated this module on exactly the
 * same set, so nobody needs a grant and nobody gains a right: whoever could file an
 * autorisation there can file one here. Inventing AUTORISATION_* codes would have meant a
 * migration whose first effect was taking the feature away from everyone until an
 * administrator noticed.
 *
 * SETTLE_LEAVES is the override, as throughout this module: it lets HR file on somebody's
 * behalf, edit a decided request, and decide one they are not the responsable for. Read from
 * the token, never taken as a parameter.
 */
@RestController
@RequestMapping("/api/hr/autorisations")
@RequiredArgsConstructor
public class AutorisationController {

    private final AutorisationService service;
    private final AutorisationMapper mapper;
    private final com.daf360.rh.export.AbsenceExportBalances exportBalances;
    private final AutorisationRulesAdminService rulesAdmin;

    /** Sortable columns, as an allow-list — the value reaches a JPA Sort. */
    private static final Set<String> SORTABLE = Set.of(
            "dateAutorisation", "startTime", "dureeMinutes", "etatDemande", "createdAt", "dateValidation");

    // ═══ The form ════════════════════════════════════════════════════════════

    /**
     * The caps in force for this employee and what is left of the monthly one.
     *
     * {@code date} = the day the form is about: the monthly figures are those of ITS month, the
     * one {@code assertFits} will check (default: the current month). {@code excludeId} = the
     * pending request being edited, which must not count against itself — same as the check.
     */
    @GetMapping("/quota")
    @PreAuthorize("hasAuthority('ADD_LEAVE') or hasAuthority('GET_LEAVES')")
    public AutorisationQuotaDto quota(@RequestParam(required = false)
                                      @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                                      @RequestParam(required = false) Long excludeId,
                                      Authentication auth) {
        return service.quotaOf(actorId(auth), date, excludeId);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('ADD_LEAVE')")
    @ResponseStatus(HttpStatus.CREATED)
    public AutorisationDto create(@Valid @RequestBody AutorisationCreate dto,
                                  @RequestParam(defaultValue = "fr") String lang,
                                  Authentication auth) {
        return mapper.toDto(service.create(dto, actorId(auth)), lang);
    }

    /** Edit — own pending request, or anything with SETTLE_LEAVES. */
    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('ADD_LEAVE') or hasAuthority('SETTLE_LEAVES')")
    public AutorisationDto update(@PathVariable Long id,
                                  @Valid @RequestBody AutorisationCreate dto,
                                  @RequestParam(defaultValue = "fr") String lang,
                                  Authentication auth) {
        return mapper.toDto(service.update(id, dto, actorId(auth), canSettle(auth)), lang);
    }

    /** The employee takes back their own pending request. ADD_LEAVE: whoever files may unfile. */
    @PutMapping("/{id}/withdraw")
    @PreAuthorize("hasAuthority('ADD_LEAVE')")
    public AutorisationDto withdraw(@PathVariable Long id,
                                    @Valid @RequestBody LeaveWithdrawRequest body,
                                    @RequestParam(defaultValue = "fr") String lang,
                                    Authentication auth) {
        return mapper.toDto(service.withdraw(id, body.getMotif(), actorId(auth)), lang);
    }

    // ═══ Deciding ════════════════════════════════════════════════════════════

    @PutMapping("/{id}/decision")
    @PreAuthorize("hasAuthority('RESPONSE_LEAVE')")
    public AutorisationDto decide(@PathVariable Long id,
                                  @Valid @RequestBody AutorisationDecision body,
                                  @RequestParam(defaultValue = "fr") String lang,
                                  Authentication auth) {
        return mapper.toDto(service.decide(id, body, actorId(auth), canSettle(auth)), lang);
    }

    @PutMapping("/{id}/archive")
    @PreAuthorize("hasAuthority('DELETE_LEAVE')")
    public AutorisationDto archive(@PathVariable Long id,
                                   @RequestParam(defaultValue = "fr") String lang,
                                   Authentication auth) {
        return mapper.toDto(service.archive(id, actorId(auth)), lang);
    }

    // ═══ Régularisation ══════════════════════════════════════════════════════

    /** HR records an absence that already happened — filed already approved. */
    @PostMapping("/settle/{collaborateurId}")
    @PreAuthorize("hasAuthority('SETTLE_LEAVES')")
    @ResponseStatus(HttpStatus.CREATED)
    public AutorisationDto settle(@PathVariable Long collaborateurId,
                                  @Valid @RequestBody AutorisationCreate dto,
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

    /** The approver's queue. */
    @GetMapping("/queue")
    @PreAuthorize("hasAuthority('GET_LEAVES') or hasAuthority('RESPONSE_LEAVE')")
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

    /** Everyone reporting into the caller, down the role hierarchy. */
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

    /** Country-wide, bounded by the caller's role pays scope. */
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
        return envelope(service.global(paysId, etats(request), from, to, search,
                PageRequest.of(page, size, sortOf(sort, dir))), lang);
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
        List<AutorisationDto> rows = mapper.toDtos(service.global(paysId, etats(request), from, to, search,
                PageRequest.of(0, XlsxExport.MAX_ROWS, sortOf(sort, dir))).getContent(), lang);
        boolean fr = !"en".equalsIgnoreCase(lang);
        // Les trois soldes (congé, autorisation, télétravail) et leur consommation de l'année, dans
        // les trois exports, par collaborateur (2026-12-30).
        var figures = exportBalances.all(rows.stream().map(AutorisationDto::getCollaborateurId).toList());
        return XlsxExport.response("autorisations.xlsx", fr ? "Autorisations" : "Short absences",
                com.daf360.rh.export.AbsenceExportBalances.withBalancesHeaders(fr,
                fr ? List.of("Matricule", "Collaborateur", "Date", "Début", "Fin", "Durée (min)", "État", "Responsable",
                             "Décidé le", "Décidé par", "Motif", "Motif de refus", "Motif d'annulation", "Saisi par")
                   : List.of("Employee ID", "Employee", "Date", "Start", "End", "Duration (min)", "State", "Manager",
                             "Decided on", "Decided by", "Reason", "Rejection reason", "Cancellation reason", "Filed by")),
                rows.stream().map(d -> {
                    var cells = new java.util.ArrayList<Object>(java.util.Arrays.<Object>asList(
                        d.getCollaborateurMatricule(), d.getCollaborateurNom(), d.getDateAutorisation(), d.getStartTime(), d.getEndTime(),
                        d.getDureeMinutes(), XlsxExport.stateLabel(d.getEtatDemande(), lang), d.getResponsableNom(),
                        d.getDateValidation(), d.getDecidedByNom(), d.getReason(), d.getMotifRefus(),
                        d.getMotifAnnulation(), d.getCreatedByNom()));
                    cells.addAll(com.daf360.rh.export.AbsenceExportBalances.cells(figures.get(d.getCollaborateurId()), fr));
                    return (List<Object>) cells;
                }).toList());
    }

    /**
     * KPI counts for whichever queue is open.
     *
     * Each scope asks for the codes of its list (review RH-039): the endpoint was open to any
     * signed-in user, and scope=global handed out the totals of the whole country perimeter.
     *   manager → GET_LEAVES | RESPONSE_LEAVE   (as /queue)
     *   team    → GET_EMPLOYEES_LEAVES           (as /team, review RH-041)
     *   global  → GET_GLOBAL_LEAVES              (as /global)
     *   mine    → ADD_LEAVE | GET_LEAVES          (as /mine)
     * Any other value is refused.
     */
    @GetMapping("/counts")
    @PreAuthorize("isAuthenticated()")
    public Map<String, Long> counts(@RequestParam(defaultValue = "mine") String scope,
                                    @RequestParam(required = false) List<Long> paysId,
                                    Authentication auth) {
        boolean allowed = switch (scope) {
            case "manager" -> has(auth, "GET_LEAVES") || has(auth, "RESPONSE_LEAVE");
            case "team"    -> has(auth, "GET_EMPLOYEES_LEAVES");
            case "global"  -> has(auth, "GET_GLOBAL_LEAVES");
            case "mine"    -> has(auth, "ADD_LEAVE") || has(auth, "GET_LEAVES");
            default        -> false;
        };
        if (!allowed) {
            throw new AccessDeniedException("Compteurs non autorisés pour ce périmètre.");
        }
        return service.counts(actorId(auth), scope, paysId);
    }

    private static boolean has(Authentication auth, String code) {
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> code.equals(a.getAuthority()));
    }

    // ═══ Administration — the per-entity rules ═══════════════════════════════

    /**
     * The entities this caller may administer, with their quotas.
     *
     * The admin screen is built from this and nothing else, so it can never offer an entity
     * the save would refuse — the trap the holidays screen fell into.
     */
    @GetMapping("/admin/rules")
    @PreAuthorize("hasAuthority('ADMIN_REGIMES')")   // review RH-050: ADMIN_LISTS, GET_PAYS removed
    public List<AutorisationRulesDto> rules() {
        return rulesAdmin.list();
    }

    @PutMapping("/admin/rules/{paysId}")
    @PreAuthorize("hasAuthority('ADMIN_REGIMES')")   // review RH-050: ADMIN_LISTS removed
    public AutorisationRulesDto updateRules(@PathVariable Long paysId,
                                            @RequestBody AutorisationRulesDto body,
                                            Authentication auth) {
        return rulesAdmin.update(paysId, body, actorId(auth));
    }

    // ═══ Plumbing ════════════════════════════════════════════════════════════

    private static Sort sortOf(String key, String dir) {
        // « etat » = the État column of the list (its badge): the stored etatDemande. Unknown to
        // SORTABLE, it used to fall back to the date order while the header showed an arrow.
        String k = "etat".equals(key) ? "etatDemande" : key;
        String field = (k != null && SORTABLE.contains(k)) ? k : "dateAutorisation";
        return Sort.by("asc".equalsIgnoreCase(dir) ? Sort.Direction.ASC : Sort.Direction.DESC, field);
    }

    private Map<String, Object> envelope(Page<Autorisation> rows, String lang) {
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

    /** Read from the token rather than trusted from a parameter. */
    private boolean canSettle(Authentication auth) {
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "SETTLE_LEAVES".equals(a.getAuthority()));
    }
}
