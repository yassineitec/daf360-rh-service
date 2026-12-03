package com.daf360.rh.history;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * « Activité » of Admin › Catalogue offboarding for one pays (and one contract type when given):
 * tasks added, edited (before → after), activated / deactivated, removed — newest first, each
 * line naming its task. Removal is a soft delete, so every logged task still has its row.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CatalogActivityService {

    private final AuditActivityReader reader;
    private final JdbcTemplate        jdbc;

    public List<ProfileHistoryService.Entry> getActivity(Long paysId, String contractType) {
        Map<String, String> labels = new HashMap<>();
        String sql = "SELECT id, task_label FROM [dbo].[offboarding_task_catalog] WHERE pays_id = ?"
                + (contractType != null && !contractType.isBlank() ? " AND contract_type = ?" : "");
        Object[] args = contractType != null && !contractType.isBlank() ? new Object[]{paysId, contractType} : new Object[]{paysId};
        jdbc.query(sql, rs -> { labels.put(String.valueOf(rs.getLong("id")), rs.getString("task_label")); }, args);

        List<ProfileHistoryService.Entry> out = new ArrayList<>();
        for (AuditActivityReader.Row r : reader.rows(List.of("OffboardingTaskCatalog"), null, 3000)) {
            if (!labels.containsKey(r.entityId())) continue;
            Map<String, String> after = reader.values(r.newV());
            String label = after.getOrDefault("taskLabel", labels.get(r.entityId()));
            List<ProfileHistoryService.Change> changes = reader.changes(r.oldV(), r.newV(), Set.of()).stream()
                    .filter(c -> !"taskLabel".equals(c.field()) || c.before() != null || "CREATE_CATALOG_TASK".equals(r.action()))
                    .toList();
            out.add(new ProfileHistoryService.Entry("A-" + r.id(), category(r.action()), r.action(), r.at(),
                    r.userId(), null, label, null, changes));
        }
        Map<Long, String> names = reader.names(out.stream().map(ProfileHistoryService.Entry::userId).toList());
        return out.stream()
                .map(e -> new ProfileHistoryService.Entry(e.id(), e.category(), e.eventType(), e.performedAt(), e.userId(),
                        e.userId() == null ? null : names.get(e.userId()), e.reference(), e.comment(), e.changes()))
                .toList();
    }

    private static String category(String action) {
        if (action == null) return "MODIFICATION";
        return switch (action) {
            case "CREATE_CATALOG_TASK" -> "AJOUT";
            case "ACTIVATE_CATALOG_TASK", "DEACTIVATE_CATALOG_TASK" -> "STATUT";
            case "DELETE_CATALOG_TASK" -> "SUPPRESSION";
            default -> "MODIFICATION";
        };
    }
}
