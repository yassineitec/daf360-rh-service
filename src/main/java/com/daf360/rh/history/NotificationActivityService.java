package com.daf360.rh.history;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * « Activité » of Admin › Notifications: routing rules created and edited (before → after),
 * recipients added and removed, an event type's default entity changed — newest first, each
 * line naming its event. With {@code eventTypeId}, only that event's lines (its detail page).
 * Removals logged before they named their rule cannot be placed and only show unfiltered.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class NotificationActivityService {

    private static final Set<String> HIDDEN = Set.of("roleId", "recipientId");

    private final AuditActivityReader reader;
    private final JdbcTemplate        jdbc;

    public List<ProfileHistoryService.Entry> getActivity(Long eventTypeId) {
        Map<String, String> ruleToEvent = new HashMap<>();
        Map<String, String> eventLabels = new HashMap<>();
        jdbc.query("SELECT id, COALESCE(label_fr, event_code) AS label FROM [dbo].[notification_event_types]",
                rs -> { eventLabels.put(String.valueOf(rs.getLong("id")), rs.getString("label")); });
        jdbc.query("SELECT id, event_type_id FROM [dbo].[notification_routing_rules]",
                rs -> { ruleToEvent.put(String.valueOf(rs.getLong("id")), String.valueOf(rs.getLong("event_type_id"))); });

        List<ProfileHistoryService.Entry> out = new ArrayList<>();
        for (AuditActivityReader.Row r : reader.rows(List.of("NOTIFICATION_RULE", "NOTIFICATION_EVENT_TYPE"), null, 3000)) {
            String action = r.action() == null ? "" : r.action();
            String event = "UPDATE_NOTIFICATION_EVENT_TYPE".equals(action) ? r.entityId()
                    : r.entityId() != null ? ruleToEvent.get(r.entityId()) : null;
            if (eventTypeId != null && !String.valueOf(eventTypeId).equals(event)) continue;

            String category = action.startsWith("ADD_") || action.startsWith("REMOVE_") ? "DESTINATAIRES"
                    : "UPDATE_NOTIFICATION_EVENT_TYPE".equals(action) ? "EVENEMENT" : "REGLE";
            out.add(new ProfileHistoryService.Entry("A-" + r.id(), category, action, r.at(), r.userId(), null,
                    event != null ? eventLabels.get(event) : null, null, reader.changes(r.oldV(), r.newV(), HIDDEN)));
        }
        Map<Long, String> names = reader.names(out.stream().map(ProfileHistoryService.Entry::userId).toList());
        return out.stream()
                .map(e -> new ProfileHistoryService.Entry(e.id(), e.category(), e.eventType(), e.performedAt(), e.userId(),
                        e.userId() == null ? null : names.get(e.userId()), e.reference(), e.comment(), e.changes()))
                .toList();
    }
}
