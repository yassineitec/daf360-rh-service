package com.daf360.rh.internship;

import com.daf360.rh.service.sharepoint.GraphSharePointService;
import com.daf360.rh.service.sharepoint.SharePointLocationService;
import com.daf360.rh.service.sharepoint.SharePointPaths;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Copie des documents stagiaires dans SharePoint (V162, proposition A du 2026-12-21). Le disque reste la copie
 * de travail (InternDocumentStore) ; SharePoint en est la copie durable, relue si le fichier local a disparu.
 *
 * <pre>
 *   {racine INTERN_DOCUMENT du pays}            ex. Tunisia/01_HR/05_Internships/{employeeFolder}
 *     {Prénom NOM}/Personal Documents/          CV, copie CIN / passeport
 *     {Prénom NOM}/{référence}/Agreement &amp; Assignment/   convention, lettre d'affectation
 *     {Prénom NOM}/{référence}/Insurance/
 *     {Prénom NOM}/{référence}/Report &amp; Certificates/    rapport, attestation de fin de stage
 *     {Prénom NOM}/{référence}/Other Documents/             tout autre type
 * </pre>
 * Fichier : « {id}_{nom d'origine} » (deux « convention.pdf » ne s'écrasent pas). Homonyme dans le même pays :
 * « Prénom NOM (STG-{id}) », pour ne jamais mélanger deux personnes. Le chemin obtenu est enregistré
 * (intern_documents.sharepoint_path) : la lecture ne le recalcule pas.
 *
 * Comme les copies des collaborateurs : jamais d'exception vers l'appelant, toujours après le commit et en
 * asynchrone — SharePoint absent, mal configuré ou en panne ne bloque jamais l'ajout d'un document.
 */
@Slf4j
@Component
public class InternDocumentMirror {

    public static final String KIND = SharePointLocationService.INTERN_DOCUMENT;
    static final String PERSONAL = "Personal Documents";
    static final String OTHER = "Other Documents";
    static final Map<String, String> BY_TYPE = Map.of(
            "CV", PERSONAL,
            "ID_COPY", PERSONAL,
            "AGREEMENT", "Agreement & Assignment",
            "ASSIGNMENT_LETTER", "Agreement & Assignment",
            "INSURANCE", "Insurance",
            "REPORT", "Report & Certificates",
            "COMPLETION_CERTIFICATE", "Report & Certificates");

    static final String LOAD_SQL = """
            SELECT d.id, d.file_name, d.storage_path, d.content_type, d.deleted, d.sharepoint_path,
                   i.id AS intern_id, i.first_name, i.last_name, i.pays_id, s.reference, v.value_code
            FROM dbo.intern_documents d
            JOIN dbo.interns i ON i.id = d.intern_id
            LEFT JOIN dbo.internships s ON s.id = d.internship_id
            LEFT JOIN dbo.configurable_list_values v ON v.id = d.type_value_id
            WHERE d.id = ?""";

    private final GraphSharePointService graph;
    private final SharePointLocationService locations;
    private final InternDocumentStore store;
    private final JdbcTemplate jdbc;

    public InternDocumentMirror(GraphSharePointService graph, SharePointLocationService locations,
                                InternDocumentStore store, JdbcTemplate jdbc) {
        this.graph = graph;
        this.locations = locations;
        this.store = store;
        this.jdbc = jdbc;
    }

    @Autowired @Lazy
    private InternDocumentMirror selfProxy;

    private InternDocumentMirror self() { return selfProxy != null ? selfProxy : this; }

    /** Après le commit de l'ajout (tout de suite hors transaction), sur le pool asynchrone. */
    public void mirrorAfterCommit(Long docId) {
        if (docId == null || !graph.isConfigured()) return;
        Runnable r = () -> self().mirrorAsync(docId);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { r.run(); }
            });
        } else {
            r.run();
        }
    }

    @Async
    public void mirrorAsync(Long docId) {
        try {
            mirror(docId);
        } catch (Exception e) {
            log.warn("Copie SharePoint du document stagiaire {} impossible (copie locale conservée) : {}", docId, e.getMessage());
        }
    }

    /** Copie un document ; true si la copie existe à la fin (déjà faite ou faite maintenant). */
    public boolean mirror(Long docId) {
        List<Map<String, Object>> rows = jdbc.queryForList(LOAD_SQL, docId);
        if (rows.isEmpty()) return false;
        Map<String, Object> r = rows.get(0);
        if (Boolean.TRUE.equals(r.get("deleted"))) return false;
        if (r.get("sharepoint_path") != null) return true;
        Long internId = ((Number) r.get("intern_id")).longValue();
        Long paysId = r.get("pays_id") == null ? null : ((Number) r.get("pays_id")).longValue();
        String folder = folderFor(paysId, internId, (String) r.get("first_name"), (String) r.get("last_name"),
                (String) r.get("reference"), (String) r.get("value_code"));
        if (folder == null) return false;
        byte[] bytes = store.read((String) r.get("storage_path"), (String) r.get("file_name"),
                (String) r.get("content_type")).bytes();
        String fileName = docId + "_" + SharePointPaths.safeFileName((String) r.get("file_name"), "document-" + docId);
        Optional<String> url = graph.uploadToFolder(folder, fileName, bytes);
        if (url.isEmpty()) return false;
        jdbc.update("UPDATE dbo.intern_documents SET sharepoint_path = ? WHERE id = ?", SharePointPaths.join(folder, fileName), docId);
        log.info("Document stagiaire {} copié sur SharePoint : {}", docId, url.get());
        return true;
    }

    /** Le dossier SharePoint d'un document, ou null quand le pays n'a pas d'emplacement INTERN_DOCUMENT. */
    String folderFor(Long paysId, Long internId, String firstName, String lastName, String reference, String typeCode) {
        if (paysId == null) return null;
        String template = locations.templateForCode(paysId, KIND).orElse(null);
        if (template == null) return null;
        String name = SharePointPaths.squash(((firstName == null ? "" : firstName) + " " + (lastName == null ? "" : lastName)));
        name = SharePointPaths.safeFileName(name, "STG-" + internId);
        if (hasHomonym(paysId, internId, name)) name = name + " (STG-" + internId + ")";
        String base = template.replace(SharePointPaths.EMPLOYEE_FOLDER_TOKEN, name);
        String sub = typeCode == null ? OTHER : BY_TYPE.getOrDefault(typeCode.trim().toUpperCase(), OTHER);
        if (PERSONAL.equals(sub)) return SharePointPaths.join(base, PERSONAL);
        if (reference == null || reference.isBlank()) return SharePointPaths.join(base, sub);
        return SharePointPaths.join(base, SharePointPaths.safeFileName(reference, "STG-" + internId), sub);
    }

    private boolean hasHomonym(Long paysId, Long internId, String name) {
        List<Map<String, Object>> others = jdbc.queryForList(
                "SELECT first_name, last_name FROM dbo.interns WHERE pays_id = ? AND id <> ?", paysId, internId);
        for (Map<String, Object> o : others) {
            String other = SharePointPaths.squash((o.get("first_name") == null ? "" : o.get("first_name")) + " "
                    + (o.get("last_name") == null ? "" : o.get("last_name")));
            if (SharePointPaths.sameSegment(name, other)) return true;
        }
        return false;
    }

    /** La copie SharePoint d'un document (lecture de secours). */
    public Optional<byte[]> fetch(String sharepointPath) {
        if (sharepointPath == null || sharepointPath.isBlank() || !graph.isConfigured()) return Optional.empty();
        return graph.downloadFile(sharepointPath);
    }
}
