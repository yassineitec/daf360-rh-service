package com.daf360.rh.history;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * « Activité » panel of Admin › Types d'absence: every creation, edit (before → after),
 * activation and retirement of a type, newest first, each line naming its type.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AbsenceTypeActivityService {

    private final AuditActivityReader reader;
    private final JdbcTemplate        jdbc;

    public List<ProfileHistoryService.Entry> getActivity() {
        Map<String, String> labels = new HashMap<>();
        jdbc.query("SELECT id, COALESCE(label_fr, code) AS label FROM [dbo].[AbsenceTypes]",
                rs -> { labels.put(String.valueOf(rs.getLong("id")), rs.getString("label")); });

        List<ProfileHistoryService.Entry> out = new ArrayList<>();
        for (AuditActivityReader.Row r : reader.rows(List.of("AbsenceType"), null, 2000)) {
            Map<String, String> after = reader.values(r.newV());
            Map<String, String> before = reader.values(r.oldV());
            String label = after.getOrDefault("labelFr", before.getOrDefault("labelFr", labels.get(r.entityId())));
            List<ProfileHistoryService.Change> changes = reader.changes(r.oldV(), r.newV(), Set.of()).stream()
                    // The label is only carried to name the line when it did not change.
                    .filter(c -> !"labelFr".equals(c.field()) || !Objects.equals(c.before(), c.after()))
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
            case "CREATE_ABSENCE_TYPE" -> "CREATION";
            case "ACTIVATE_ABSENCE_TYPE", "DEACTIVATE_ABSENCE_TYPE" -> "STATUT";
            case "RETIRE_ABSENCE_TYPE" -> "SUPPRESSION";
            default -> "MODIFICATION";
        };
    }
}
