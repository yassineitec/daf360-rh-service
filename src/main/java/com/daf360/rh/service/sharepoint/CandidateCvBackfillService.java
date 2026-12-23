package com.daf360.rh.service.sharepoint;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Rattrapage des CV candidats absents de SharePoint (V166) : tout CV dont
 * {@code candidates.cv_sharepoint_path} est NULL — dépôt antérieur à V166, Graph en panne au moment du
 * dépôt, service redémarré pendant la copie asynchrone, pays configuré après coup.
 *
 * <p>Chaque nuit à 03:00 (après la synchro documents de 02:30, même interrupteur
 * {@code app.sharepoint.document-sync-enabled}) et à la demande depuis Administration › SharePoint.
 * Rejouable sans risque : {@link CandidateCvMirror#mirror} ne fait rien pour un CV déjà copié.
 *
 * <p>Le résultat du dernier passage est gardé en mémoire (pas de table) : il sert à l'écran juste
 * après un lancement manuel ; le détail par candidat est dans les logs.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CandidateCvBackfillService {

    @Value("${app.sharepoint.document-sync-enabled:true}")
    private boolean enabled;

    private final CandidateCvMirror mirror;
    private final GraphSharePointService graph;

    private final AtomicBoolean running = new AtomicBoolean(false);

    /** One pass. Live while running (volatile: written by the worker, read by the status endpoint). */
    public static final class Report {
        public final OffsetDateTime startedAt = OffsetDateTime.now();
        public volatile OffsetDateTime finishedAt;
        public volatile int total, processed, copied, already, noFile, noPath, failed;
        /** The pass could not run at all (SharePoint not configured, query failed). */
        public volatile String fatalError;

        @Override public String toString() {
            return "cv=" + processed + "/" + total + " copies=" + copied + " deja=" + already
                    + " fichier_absent=" + noFile + " sans_chemin=" + noPath + " echecs=" + failed;
        }
    }

    private volatile Report last;

    public boolean isRunning() { return running.get(); }

    /** The pass in flight, or the last finished one; null if none since the service started. */
    public Report lastReport() { return last; }

    /** Every night, after the SharePoint → dossier sync (02:30). */
    @Scheduled(cron = "0 0 3 * * *")
    public void nightly() {
        if (!enabled) return;
        if (!running.compareAndSet(false, true)) return;
        try {
            runPass();
        } finally {
            running.set(false);
        }
    }

    /**
     * Manual trigger: runs in the background (one Graph upload per CV — far past a proxy timeout
     * on the first pass). False when a pass is already running.
     */
    public boolean startInBackground() {
        if (!running.compareAndSet(false, true)) return false;
        Thread worker = new Thread(() -> {
            try {
                runPass();
            } finally {
                running.set(false);
            }
        }, "candidate-cv-backfill");
        worker.setDaemon(true);
        worker.start();
        return true;
    }

    Report runPass() {
        Report report = new Report();
        last = report;
        try {
            if (!graph.isConfigured()) {
                report.fatalError = "SharePoint non configuré (MS_GRAPH_*)";
                return report;
            }
            List<Long> ids = mirror.pendingIds();
            report.total = ids.size();
            for (Long id : ids) {
                CandidateCvMirror.Result result;
                try {
                    result = mirror.mirror(id);
                } catch (Exception e) {
                    log.warn("Rattrapage SharePoint du CV du candidat {} en échec : {}", id, e.getMessage());
                    result = CandidateCvMirror.Result.FAILED;
                }
                switch (result) {
                    case COPIED  -> report.copied++;
                    case ALREADY, NO_CV -> report.already++;
                    case NO_FILE -> report.noFile++;
                    case NO_PATH -> report.noPath++;
                    case FAILED  -> report.failed++;
                }
                report.processed++;
            }
        } catch (Exception e) {
            report.fatalError = e.getMessage();
            log.error("Rattrapage SharePoint des CV candidats interrompu : {}", e.getMessage(), e);
        } finally {
            report.finishedAt = OffsetDateTime.now();
            log.info("Rattrapage SharePoint des CV candidats terminé : {}", report);
        }
        return report;
    }
}
