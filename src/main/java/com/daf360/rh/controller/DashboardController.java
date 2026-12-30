package com.daf360.rh.controller;

import com.daf360.rh.common.PreviewResponse;
import com.daf360.rh.dto.dashboard.*;
import com.daf360.rh.service.DashboardService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * {@code paysId} : un ou plusieurs pays (drapeaux cochés dans la navbar), en liste
 * ({@code paysId=179,64} ou {@code paysId=179&paysId=64}). Absent = « Tous les pays » du
 * périmètre du rôle. Voir {@code TenantService#resolvePaysList}.
 *
 * <p>Review RH-030 — each endpoint is read by the users who may read its data (they were all
 * open to any token). Mirror: {@code modules/home/home-access.ts} in the rh-frontend.
 * <ul>
 *   <li>aggregates and joiners (/stats, /workforce, /completion, /nouveaux-employes): the
 *       profile list readers ({@code PROFILE_ACCESS.LIST});</li>
 *   <li>/missing-documents: the dossier's Documents tab readers ({@code ProfileAccess.DOCUMENTS});</li>
 *   <li>/fin-periode-essai, /fin-contrat: the Contrats tab readers ({@code ProfileAccess.CONTRACTS});</li>
 *   <li>/anniversaires: whoever opens the page — {@code VIEW_DASHBOARD} (2026-12-11, V151; was
 *       every authenticated user) — day and month only, never the year.</li>
 * </ul>
 * The page itself is gated by {@code VIEW_DASHBOARD} in the rh-frontend; the other endpoints
 * keep their block code only (the same data is readable on its own screen with that code).
 * /weekly-stats, /recruitment-stats and /recent-activity were removed (no caller).
 */
@RestController
@RequestMapping("/api/hr/dashboard")
@RequiredArgsConstructor
public class DashboardController {

    private final DashboardService dashboardService;

    /** PROFILE_ACCESS.LIST of the rh-frontend (the « Profils » list readers). */
    private static final String LIST =
            "hasAnyAuthority('RH_VIEW_PROFILES','HR_CREATE_PROFILE','HR_UPDATE_PROFILE')";
    /** ProfileAccess.DOCUMENTS — the Documents tab readers. */
    private static final String DOCUMENTS =
            "hasAnyAuthority('RH_VIEW_EMPLOYEE_DOCUMENTS','HR_UPDATE_PROFILE')";

    @GetMapping("/stats")
    @PreAuthorize(LIST)
    public ResponseEntity<DashboardStatsDto> getStats(
            @RequestParam(required = false) List<Long> paysId) {
        return ResponseEntity.ok(dashboardService.getStats(paysId));
    }

    @GetMapping("/workforce")
    @PreAuthorize(LIST)
    public ResponseEntity<WorkforceStatsDto> getWorkforce(
            @RequestParam(required = false) List<Long> paysId,
            @RequestParam(required = false) Long departmentId) {
        return ResponseEntity.ok(dashboardService.getWorkforceStats(paysId, departmentId));
    }

    @GetMapping("/completion")
    @PreAuthorize(LIST)
    public ResponseEntity<ProfileCompletionDto> getCompletion(
            @RequestParam(required = false) List<Long> paysId) {
        return ResponseEntity.ok(dashboardService.getCompletion(paysId));
    }

    @GetMapping("/fin-periode-essai")
    @PreAuthorize("@profileAccess.canReadContracts(authentication)")
    public ResponseEntity<PreviewResponse<ProbationAlertDto>> getProbation(
            @RequestParam(defaultValue = "30") int joursMax,
            @RequestParam(required = false) List<Long> paysId) {
        return ResponseEntity.ok(dashboardService.getProbationAlerts(joursMax, paysId));
    }

    /** Fixed-term contracts (every nature but CDI) ending within {@code joursMax} days. */
    @GetMapping("/fin-contrat")
    @PreAuthorize("@profileAccess.canReadContracts(authentication)")
    public ResponseEntity<PreviewResponse<ContractEndAlertDto>> getContractEnds(
            @RequestParam(defaultValue = "30") int joursMax,
            @RequestParam(required = false) List<Long> paysId) {
        return ResponseEntity.ok(dashboardService.getContractEndAlerts(joursMax, paysId));
    }

    @GetMapping("/anniversaires")
    @PreAuthorize("hasAuthority('VIEW_DASHBOARD')")
    public ResponseEntity<List<AnniversaireDto>> getAnniversaires(
            @RequestParam(required = false) List<Long> paysId) {
        return ResponseEntity.ok(dashboardService.getAnniversaires(0, paysId));
    }

    @GetMapping("/nouveaux-employes")
    @PreAuthorize(LIST)
    public ResponseEntity<List<NouvelEmployeDto>> getNouveaux(
            @RequestParam(defaultValue = "10") int limit,
            @RequestParam(required = false) List<Long> paysId) {
        return ResponseEntity.ok(dashboardService.getNouveauxEmployes(limit, paysId));
    }

    @GetMapping("/missing-documents")
    @PreAuthorize(DOCUMENTS)
    public ResponseEntity<PreviewResponse<MissingDocumentDto>> getMissingDocuments(
            @RequestParam(required = false) List<Long> paysId,
            // false = aperçu de la carte d'accueil (5 collaborateurs) ; true = liste complète
            // de la pop-up « Voir tout ».
            @RequestParam(defaultValue = "false") boolean all,
            // REQUIRED = documents obligatoires du pays (carte, défaut) ; ALL = tous les types
            // du pays (filtre « Documents » de la pop-up).
            @RequestParam(defaultValue = "REQUIRED") String scope) {
        return ResponseEntity.ok(dashboardService.getMissingDocuments(paysId, all,
                "ALL".equalsIgnoreCase(scope)));
    }
}
