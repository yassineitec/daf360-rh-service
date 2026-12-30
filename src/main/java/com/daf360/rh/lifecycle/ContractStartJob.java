package com.daf360.rh.lifecycle;

import com.daf360.rh.repository.EmployeeContractRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Daily, at 07:30 — before the 08:00 alerts, so a trial that starts today is already in
 * « Période d'essai » when its alert is computed.
 *
 * <p>Starts every contract whose start date has come and that is still waiting
 * (spec: « Recrutement → Période d'essai : signature du contrat — démarrage immédiat »):
 * CDI/CDD/CIVP in RECRUTEMENT with their signed contract attached (V171), stages with a signed convention, freelances with a signed
 * contrat de prestation, détachements with a signed agreement. Signatures themselves are
 * never assumed: a CDI without its signed contract, a stage still at « Candidature » or a freelance at « Sourcing » waits for RH.
 *
 * <p>This also clears the backlog: contracts created before 2026-11-30 were never started
 * by anything and sat in RECRUTEMENT. Those with a signed contract are started on the first run.
 *
 * <p>Not transactional itself: each contract is started in its own transaction
 * (EmployeeLifecycleService is @Transactional), so one failure never undoes the others.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ContractStartJob {

    private final EmployeeContractRepository contractRepo;
    private final EmployeeLifecycleService   lifecycleService;

    private final ReentrantLock running = new ReentrantLock();

    @Scheduled(cron = "0 30 7 * * ?")
    public void scheduledRun() {
        runNow();
    }

    /** @return how many contracts were started; -1 when a run was already in progress. */
    public int runNow() {
        if (!running.tryLock()) {
            log.warn("Contract start job already running — this trigger is ignored");
            return -1;
        }
        try {
            LocalDate today = LocalDate.now();
            int started = 0;
            int waiting = 0;
            for (Long id : contractRepo.findIdsWaitingToStart(today)) {
                try {
                    if (lifecycleService.startDueContract(id, today)) started++;
                    else waiting++;
                } catch (Exception e) {
                    log.error("Contract {} could not be started: {}", id, e.getMessage());
                }
            }
            log.info("=== CONTRACT START JOB: {} contract(s) started, {} due but waiting for a signature ({}) ===",
                started, waiting, today);
            return started;
        } finally {
            running.unlock();
        }
    }
}
