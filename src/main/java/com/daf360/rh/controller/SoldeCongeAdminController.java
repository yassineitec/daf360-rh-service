package com.daf360.rh.controller;

import com.daf360.rh.dto.absence.SoldeCongeRulesDto;
import com.daf360.rh.service.LeaveAccrualService;
import com.daf360.rh.service.SoldeCongeAdminService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.YearMonth;
import java.util.List;

/**
 * /rh/admin › Listes configurables › « Solde congé » : acquisition mensuelle (congé, maladie,
 * autorisation) par entité. Même permission que les listes configurables.
 */
@RestController
@RequestMapping("/api/hr/admin/solde-conge")
@RequiredArgsConstructor
public class SoldeCongeAdminController {

    private final SoldeCongeAdminService service;
    private final LeaveAccrualService accrualService;

    @GetMapping
    @PreAuthorize("hasPermission(null,'ADMIN_LISTS')")
    public List<SoldeCongeRulesDto> list() {
        return service.list();
    }

    /** Pays du périmètre pas encore listés — pour « Ajouter un pays ». */
    @GetMapping("/available")
    @PreAuthorize("hasPermission(null,'ADMIN_LISTS')")
    public List<SoldeCongeRulesDto> available() {
        return service.available();
    }

    @PutMapping("/{paysId}")
    @PreAuthorize("hasPermission(null,'ADMIN_LISTS')")
    public SoldeCongeRulesDto update(@PathVariable Long paysId,
                                     @RequestBody SoldeCongeRulesDto body,
                                     Authentication auth) {
        return service.update(paysId, body, actorId(auth));
    }

    /**
     * « Appliquer le mois » : ajoute aux soldes l'acquisition du mois (par défaut le mois en
     * cours) sans attendre le traitement de nuit. Sans effet pour qui l'a déjà reçue ce mois-là.
     */
    @PostMapping("/accruals/run")
    @PreAuthorize("hasPermission(null,'ADMIN_LISTS')")
    public LeaveAccrualService.AccrualResult runAccrual(@RequestParam(required = false) String month,
                                                        Authentication auth) {
        YearMonth ym = month == null || month.isBlank() ? YearMonth.now() : YearMonth.parse(month);
        if (ym.isAfter(YearMonth.now())) {
            throw new com.daf360.rh.exception.AppException(com.daf360.rh.exception.ErrorCode.INVALID_TRANSITION,
                    "Impossible d'acquérir un mois futur : " + ym);
        }
        return accrualService.accrue(ym, actorId(auth));
    }

    private Long actorId(Authentication auth) {
        if (auth == null || auth.getPrincipal() == null) {
            throw new AccessDeniedException("Utilisateur non authentifié");
        }
        try {
            return Long.valueOf(auth.getPrincipal().toString());
        } catch (NumberFormatException e) {
            throw new AccessDeniedException("Utilisateur non identifié");
        }
    }
}
