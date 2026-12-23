package com.daf360.rh.service.sharepoint;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Paths;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;

/**
 * Copie des CV candidats dans SharePoint (V166). Le disque reste la copie de travail
 * ({@code candidates.cv_path}) ; SharePoint en est la copie durable, relue si le fichier local a disparu.
 *
 * <pre>
 *   {racine CANDIDATE_CV du pays}        ex. Tunisia/01_HR/06_Talents Acquisation/{employeeFolder}
 *     {Prénom NOM}/{id}_{aaaaMMjj-HHmmss}_{nom d'origine}
 * </pre>
 * Un dossier par « Prénom NOM » (décision du 2026-12-22) : une nouvelle candidature de la même personne
 * crée une nouvelle fiche, son CV rejoint les précédents. Le préfixe {@code {id}_} empêche deux fiches
 * homonymes de s'écraser ; l'horodatage garde les CV remplacés (PUT Graph remplace un nom identique).
 * Le chemin obtenu est enregistré ({@code candidates.cv_sharepoint_path}) : la lecture ne le recalcule pas.
 *
 * Comme pour les stagiaires : jamais d'exception vers l'appelant, toujours après le commit et en
 * asynchrone — SharePoint absent, mal configuré ou en panne ne bloque jamais le dépôt d'un CV.
 */
@Slf4j
@Component
public class CandidateCvMirror {

    public static final String KIND = SharePointLocationService.CANDIDATE_CV;
    static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    /** Issue d'une copie, comptée par le rattrapage. */
    public enum Result {
        /** Copiée maintenant. */                                 COPIED,
        /** Déjà copiée (rien à faire). */                         ALREADY,
        /** Pas de CV, ou fiche inconnue. */                        NO_CV,
        /** Le fichier local a disparu : rien à envoyer. */         NO_FILE,
        /** Pas d'emplacement CANDIDATE_CV pour ce pays. */          NO_PATH,
        /** SharePoint non configuré ou échec Graph. */              FAILED
    }

    static final String LOAD_SQL = """
            SELECT id, first_name, last_name, pays_id, cv_path, cv_original_name, cv_uploaded_at, cv_sharepoint_path
            FROM dbo.candidates WHERE id = ?""";

    private final GraphSharePointService graph;
    private final SharePointLocationService locations;
    private final JdbcTemplate jdbc;

    public CandidateCvMirror(GraphSharePointService graph, SharePointLocationService locations, JdbcTemplate jdbc) {
        this.graph = graph;
        this.locations = locations;
        this.jdbc = jdbc;
    }

    @Autowired @Lazy
    private CandidateCvMirror selfProxy;

    private CandidateCvMirror self() { return selfProxy != null ? selfProxy : this; }

    /** Après le commit du dépôt (tout de suite hors transaction), sur le pool asynchrone. */
    public void mirrorAfterCommit(Long candidateId) {
        if (candidateId == null) return;
        if (!graph.isConfigured()) {
            log.debug("SharePoint non configuré — CV du candidat {} gardé sur le disque seulement", candidateId);
            return;
        }
        Runnable r = () -> self().mirrorAsync(candidateId);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { r.run(); }
            });
        } else {
            r.run();
        }
    }

    @Async
    public void mirrorAsync(Long candidateId) {
        try {
            mirror(candidateId);
        } catch (Exception e) {
            log.warn("Copie SharePoint du CV du candidat {} impossible (copie locale conservée) : {}", candidateId, e.getMessage());
        }
    }

    /** The columns one copy needs. */
    record Row(Long paysId, String firstName, String lastName, String cvPath, String cvOriginalName,
               OffsetDateTime cvUploadedAt, String cvSharepointPath) {}

    /** Copie le CV courant d'un candidat. Ne lance jamais d'exception. */
    public Result mirror(Long candidateId) {
        List<Row> rows = jdbc.query(LOAD_SQL, (rs, i) -> {
            long pays = rs.getLong("pays_id");
            return new Row(rs.wasNull() ? null : pays, rs.getString("first_name"), rs.getString("last_name"),
                    rs.getString("cv_path"), rs.getString("cv_original_name"),
                    rs.getObject("cv_uploaded_at", OffsetDateTime.class), rs.getString("cv_sharepoint_path"));
        }, candidateId);
        if (rows.isEmpty()) return Result.NO_CV;
        Row r = rows.get(0);
        String cvPath = r.cvPath();
        if (cvPath == null || cvPath.isBlank()) return Result.NO_CV;
        if (r.cvSharepointPath() != null) return Result.ALREADY;
        if (!graph.isConfigured()) return Result.FAILED;

        Long paysId = r.paysId();
        String folder = folderFor(paysId, candidateId, r.firstName(), r.lastName());
        if (folder == null) {
            log.warn("CV du candidat {} non copié sur SharePoint : aucun emplacement {} pour le pays {} "
                    + "(Administration › SharePoint)", candidateId, KIND, paysId);
            return Result.NO_PATH;
        }

        byte[] bytes;
        try {
            bytes = Files.readAllBytes(Paths.get(cvPath));
        } catch (NoSuchFileException e) {
            log.warn("CV du candidat {} non copié sur SharePoint : fichier local absent ({})", candidateId, cvPath);
            return Result.NO_FILE;
        } catch (Exception e) {
            log.warn("CV du candidat {} illisible sur le disque ({}) : {}", candidateId, cvPath, e.getMessage());
            return Result.NO_FILE;
        }

        String fileName = fileName(candidateId, r.cvOriginalName(), cvPath, r.cvUploadedAt());
        Optional<String> url = graph.uploadToFolder(folder, fileName, bytes);
        if (url.isEmpty()) return Result.FAILED;

        // Only if the CV is still the one just read: a re-upload in the meantime resets the
        // pointer and schedules its own copy, which this one must not overwrite.
        int updated = jdbc.update(
                "UPDATE dbo.candidates SET cv_sharepoint_path = ? WHERE id = ? AND cv_path = ? AND cv_sharepoint_path IS NULL",
                SharePointPaths.join(folder, fileName), candidateId, cvPath);
        if (updated == 0) {
            log.info("CV du candidat {} copié sur SharePoint mais remplacé entre-temps : {}", candidateId, url.get());
        } else {
            log.info("CV du candidat {} copié sur SharePoint : {}", candidateId, url.get());
        }
        return Result.COPIED;
    }

    /** Le dossier SharePoint d'un candidat, ou null quand le pays n'a pas d'emplacement CANDIDATE_CV. */
    String folderFor(Long paysId, Long candidateId, String firstName, String lastName) {
        if (paysId == null) return null;
        String template = locations.templateForCode(paysId, KIND).orElse(null);
        if (template == null) return null;
        String name = SharePointPaths.squash((firstName == null ? "" : firstName) + " " + (lastName == null ? "" : lastName));
        name = SharePointPaths.safeFileName(name, "CAND-" + candidateId);
        return template.replace(SharePointPaths.EMPLOYEE_FOLDER_TOKEN, name);
    }

    /** « {id}_{aaaaMMjj-HHmmss}_{nom d'origine} » — unique par fiche et par dépôt. */
    static String fileName(Long candidateId, String originalName, String cvPath, OffsetDateTime uploadedAt) {
        String original = originalName;
        if (original == null || original.isBlank()) {
            // cv_path ends in « {uuid}_{original} » (CandidateService.uploadCv).
            String stored = Paths.get(cvPath).getFileName().toString();
            int us = stored.indexOf('_');
            original = us >= 0 ? stored.substring(us + 1) : stored;
        }
        String safe = SharePointPaths.safeFileName(original, "CV-" + candidateId + ".pdf");
        String stamp = uploadedAt == null ? null : STAMP.format(uploadedAt);
        return stamp == null ? candidateId + "_" + safe : candidateId + "_" + stamp + "_" + safe;
    }

    /** La copie SharePoint d'un CV (lecture de secours quand le fichier local a disparu). */
    public Optional<byte[]> fetch(String sharepointPath) {
        if (sharepointPath == null || sharepointPath.isBlank() || !graph.isConfigured()) return Optional.empty();
        return graph.downloadFile(sharepointPath);
    }

    /** Ids of candidates whose current CV has no SharePoint copy yet — the backfill's work list. */
    public List<Long> pendingIds() {
        return jdbc.queryForList(
                "SELECT id FROM dbo.candidates WHERE cv_path IS NOT NULL AND cv_sharepoint_path IS NULL ORDER BY id",
                Long.class);
    }
}
