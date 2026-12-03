package com.daf360.rh.history;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * « Activité » panel of one reference list (Admin › Listes de référence): values added, edited
 * (before → after), deleted, and the list reordered — newest first, each line naming its value.
 * A value deleted before its log named the list cannot be placed and is left out.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ListActivityService {

    private static final Set<String> HIDDEN = Set.of("listTypeId");
    private static final Pattern ID = Pattern.compile("\\d+");

    private final AuditActivityReader reader;
    private final JdbcTemplate        jdbc;

    public List<ProfileHistoryService.Entry> getActivity(Long listTypeId) {
        Map<String, String> labels = new HashMap<>();
        jdbc.query("SELECT id, COALESCE(label_fr, value_code) AS label FROM [dbo].[configurable_list_values] WHERE list_type_id = ?",
                rs -> { labels.put(String.valueOf(rs.getLong("id")), rs.getString("label")); }, listTypeId);
        String typeId = String.valueOf(listTypeId);

        List<ProfileHistoryService.Entry> out = new ArrayList<>();
        for (AuditActivityReader.Row r : reader.rows(List.of("ConfigurableListValue", "ConfigurableListType"), null, 3000)) {
            Map<String, String> before = reader.values(r.oldV());
            Map<String, String> after  = reader.values(r.newV());
            String action = r.action() == null ? "" : r.action();

            if ("REORDER_LIST_VALUES".equals(action)) {
                if (!typeId.equals(r.entityId())) continue;
                List<String> names = new ArrayList<>();
                Matcher m = ID.matcher(after.getOrDefault("orderedIds", ""));
                while (m.find()) names.add(labels.getOrDefault(m.group(), "#" + m.group()));
                out.add(new ProfileHistoryService.Entry("A-" + r.id(), "ORDRE", action, r.at(), r.userId(), null, null, null,
                        List.of(new ProfileHistoryService.Change("order", null, String.join(", ", names)))));
                continue;
            }
            boolean ofThisList = labels.containsKey(r.entityId())
                    || typeId.equals(after.get("listTypeId")) || typeId.equals(before.get("listTypeId"));
            if (!ofThisList) continue;

            String label = after.getOrDefault("labelFr", before.getOrDefault("labelFr",
                    labels.getOrDefault(r.entityId(), after.getOrDefault("valueCode", before.get("valueCode")))));
            String category;
            List<ProfileHistoryService.Change> changes;
            switch (action) {
                case "CREATE_LIST_VALUE" -> {
                    category = "AJOUT";
                    changes = reader.changes(null, r.newV(), HIDDEN);
                }
                case "DELETE_LIST_VALUE" -> {
                    category = "SUPPRESSION";
                    changes = List.of();
                }
                default -> {
                    category = "MODIFICATION";
                    changes = reader.changes(r.oldV(), r.newV(), HIDDEN);
                }
            }
            out.add(new ProfileHistoryService.Entry("A-" + r.id(), category, action, r.at(), r.userId(), null,
                    label, null, changes));
        }
        Map<Long, String> names = reader.names(out.stream().map(ProfileHistoryService.Entry::userId).toList());
        return out.stream()
                .map(e -> new ProfileHistoryService.Entry(e.id(), e.category(), e.eventType(), e.performedAt(), e.userId(),
                        e.userId() == null ? null : names.get(e.userId()), e.reference(), e.comment(), e.changes()))
                .toList();
    }
}
