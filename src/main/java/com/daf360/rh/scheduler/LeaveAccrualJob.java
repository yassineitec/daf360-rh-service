package com.daf360.rh.scheduler;

import com.daf360.rh.service.LeaveAccrualService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Acquisition mensuelle des soldes (tab « Solde congé », 2026-12-30).
 *
 * Tourne CHAQUE NUIT, pas seulement le 1er : le mois en cours n'est crédité qu'une fois
 * (historique V167), donc les nuits suivantes ne font rien — mais si le service était arrêté
 * le 1er, la nuit d'après rattrape le mois.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LeaveAccrualJob {

    private final LeaveAccrualService accrualService;

    @Scheduled(cron = "0 15 1 * * *")
    public void accrue() {
        try {
            accrualService.accrueCurrentMonth();
        } catch (Exception e) {
            // Une exécution concurrente (autre instance) bute sur l'index unique : rien n'est perdu,
            // la transaction est annulée et l'autre a crédité le mois.
            log.warn("Acquisition mensuelle des soldes : échec ({})", e.getMessage());
        }
    }
}
