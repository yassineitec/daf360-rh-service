package com.daf360.rh.history;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.*;

/**
 * « Activité » panel of an IT provisioning file (/rh/it-provisioning/:id): opened, each save
 * (equipment, licences, AD account, notes — before → after), Microsoft 365 account, closing.
 * Older saves only logged the status; they show as « mise à jour » without detail.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ItProvisioningActivityService {

    private static final Set<String> HIDDEN = Set.of("userId");

    private final AuditActivityReader reader;
    private final JdbcTemplate        jdbc;

    public List<ProfileHistoryService.Entry> getActivity(Long provisioningId) {
        List<ProfileHistoryService.Entry> out = new ArrayList<>();
        for (AuditActivityReader.Row r : reader.rows(List.of("IT_PROVISIONING"), String.valueOf(provisioningId), 1000)) {
            List<ProfileHistoryService.Change> changes = reader.changes(r.oldV(), r.newV(), HIDDEN);
            out.add(new ProfileHistoryService.Entry("A-" + r.id(), area(r.action(), changes), r.action(), r.at(),
                    r.userId(), null, null, reader.comment(r.newV()), changes));
        }
        // The file's opening (no log line: it is created when the offer is accepted).
        jdbc.query("SELECT created_at FROM [dbo].[it_provisioning] WHERE id = ?", rs -> {
            OffsetDateTime at = rs.getObject("created_at", OffsetDateTime.class);
            if (at != null) out.add(new ProfileHistoryService.Entry("C-" + provisioningId, "SUIVI", "PROVISIONING_OPENED",
                    at, null, null, null, null, List.of()));
        }, provisioningId);

        Map<Long, String> names = reader.names(out.stream().map(ProfileHistoryService.Entry::userId).toList());
        return out.stream()
                .map(e -> new ProfileHistoryService.Entry(e.id(), e.category(), e.eventType(), e.performedAt(), e.userId(),
                        e.userId() == null ? null : names.get(e.userId()), e.reference(), e.comment(), e.changes()))
                .sorted(Comparator.comparing(ProfileHistoryService.Entry::performedAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    /** The part of the file a line touched: the area of its changes when they share one. */
    private static String area(String action, List<ProfileHistoryService.Change> changes) {
        if ("SUBMIT_MS365_EMAIL".equals(action)) return "COMPTES";
        if ("COMPLETE_IT_PROVISIONING".equals(action)) return "SUIVI";
        Set<String> areas = new LinkedHashSet<>();
        for (ProfileHistoryService.Change c : changes) {
            String f = c.field();
            if (f.startsWith("asset.")) areas.add("MATERIEL");
            else if (f.startsWith("license")) areas.add("LICENCES");
            else if (f.startsWith("ad")) areas.add("COMPTES");
            else if ("notes".equals(f)) areas.add("NOTES");
        }
        return areas.size() == 1 ? areas.iterator().next() : "SUIVI";
    }
}
