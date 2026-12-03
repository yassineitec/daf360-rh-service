package com.daf360.rh.history;

import com.daf360.rh.service.AuditService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Writes Admin › SharePoint changes to the action log for its « Activité » panel: a folder path
 * saved or removed (sharepoint_locations), a document type created / edited / deactivated, and
 * its « required for a complete dossier » flag (document_types). Values are JSON {field: value}
 * of what changed; the country and the code always ride along so a line names its subject.
 * Read around the write by the controller; never fails the write it describes.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SharePointActivityLogger {

    public static final String LOCATION = "SharePointLocation";
    public static final String DOC_TYPE = "DocumentType";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate jdbc;
    private final AuditService auditService;

    /** One path row as {id, paysId, docKind, pathTemplate, isActive}; empty when there is none. */
    public Map<String, String> location(Long paysId, String kind) {
        return one("SELECT id, pays_id, doc_kind, path_template, is_active FROM [dbo].[sharepoint_locations]"
                + " WHERE pays_id = ? AND doc_kind = ?", true, paysId, kind);
    }

    public Map<String, String> locationById(Long id) {
        return one("SELECT id, pays_id, doc_kind, path_template, is_active FROM [dbo].[sharepoint_locations] WHERE id = ?",
                true, id);
    }

    public Map<String, String> docType(Long paysId, String code) {
        return one("SELECT id, pays_id, code, label_fr, label_en, is_active, sort_order, required_for_completion"
                + " FROM [dbo].[document_types] WHERE pays_id = ? AND code = ?", false, paysId, code);
    }

    public Map<String, String> docTypeById(Long id) {
        return one("SELECT id, pays_id, code, label_fr, label_en, is_active, sort_order, required_for_completion"
                + " FROM [dbo].[document_types] WHERE id = ?", false, id);
    }

    private Map<String, String> one(String sql, boolean location, Object... args) {
        try {
            List<Map<String, String>> rows = jdbc.query(sql, (rs, i) -> {
                Map<String, String> m = new LinkedHashMap<>();
                m.put("id", String.valueOf(rs.getLong("id")));
                m.put("paysId", String.valueOf(rs.getLong("pays_id")));
                if (location) {
                    m.put("docKind", rs.getString("doc_kind"));
                    m.put("pathTemplate", rs.getString("path_template"));
                    m.put("isActive", String.valueOf(rs.getBoolean("is_active")));
                } else {
                    m.put("code", rs.getString("code"));
                    m.put("labelFr", rs.getString("label_fr"));
                    m.put("labelEn", rs.getString("label_en"));
                    m.put("isActive", String.valueOf(rs.getBoolean("is_active")));
                    m.put("sortOrder", String.valueOf(rs.getInt("sort_order")));
                    m.put("requiredForCompletion", String.valueOf(rs.getBoolean("required_for_completion")));
                }
                return m;
            }, args);
            return rows.isEmpty() ? new LinkedHashMap<>() : rows.get(0);
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    /** Logs what differs between the two snapshots; nothing when nothing changed. */
    public void log(String action, String entityType, Map<String, String> before, Map<String, String> after, Long actor) {
        try {
            String id = after.getOrDefault("id", before.get("id"));
            if (id == null) return;
            Map<String, String> b = new LinkedHashMap<>();
            Map<String, String> a = new LinkedHashMap<>();
            Set<String> keys = new LinkedHashSet<>(after.keySet());
            keys.addAll(before.keySet());
            for (String k : keys) {
                if ("id".equals(k)) continue;
                if (Objects.equals(before.get(k), after.get(k))) continue;
                if (before.get(k) != null) b.put(k, before.get(k));
                a.put(k, after.get(k));
            }
            if (a.isEmpty() && b.isEmpty()) return;
            // Who / what the line is about, even when it did not change.
            for (String k : List.of("paysId", "docKind", "code", "labelFr")) {
                String v = after.getOrDefault(k, before.get(k));
                if (v != null && !a.containsKey(k)) a.put(k, v);
                if (v != null && !b.isEmpty() && !b.containsKey(k)) b.put(k, v);
            }
            auditService.log(actor != null ? actor.toString() : "SYSTEM", action, entityType, Long.valueOf(id),
                    b.isEmpty() ? null : JSON.writeValueAsString(b), JSON.writeValueAsString(a));
        } catch (Exception e) {
            log.warn("SharePoint activity not logged ({}): {}", action, e.getMessage());
        }
    }
}
