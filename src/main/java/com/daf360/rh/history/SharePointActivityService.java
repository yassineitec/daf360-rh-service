package com.daf360.rh.history;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * « Activité » of Admin › SharePoint: folder paths and document types changed, newest first,
 * each line naming its country and document type (« TN · Fiche de paie »).
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class SharePointActivityService {

    /** Carried to name the line; shown in its reference, not as changes. */
    private static final Set<String> HIDDEN = Set.of("paysId", "docKind", "code");

    private final AuditActivityReader reader;
    private final JdbcTemplate        jdbc;

    public List<ProfileHistoryService.Entry> getActivity() {
        Map<String, String> iso = new HashMap<>();
        jdbc.query("SELECT id, COALESCE(iso_code, french_label) AS iso FROM [dbo].[pays]",
                rs -> { iso.put(String.valueOf(rs.getLong("id")), rs.getString("iso")); });

        List<ProfileHistoryService.Entry> out = new ArrayList<>();
        for (AuditActivityReader.Row r : reader.rows(
                List.of(SharePointActivityLogger.LOCATION, SharePointActivityLogger.DOC_TYPE), null, 3000)) {
            Map<String, String> after = reader.values(r.newV());
            Map<String, String> before = reader.values(r.oldV());
            String pays = after.getOrDefault("paysId", before.get("paysId"));
            String subject = after.getOrDefault("labelFr", after.getOrDefault("docKind", after.getOrDefault("code",
                    before.getOrDefault("labelFr", before.getOrDefault("docKind", before.get("code"))))));
            String ref = (pays != null ? iso.getOrDefault(pays, "#" + pays) + " · " : "") + (subject != null ? subject : "");
            String action = r.action() == null ? "" : r.action();
            String category = action.contains("LOCATION") ? "CHEMINS" : action.contains("REQUIRED") ? "OBLIGATOIRES" : "TYPES";
            out.add(new ProfileHistoryService.Entry("A-" + r.id(), category, action, r.at(), r.userId(), null,
                    ref.isBlank() ? null : ref, null,
                    reader.changes(r.oldV(), r.newV(), HIDDEN).stream()
                            .filter(c -> !"labelFr".equals(c.field()) || c.before() != null || action.startsWith("CREATE"))
                            .toList()));
        }
        Map<Long, String> names = reader.names(out.stream().map(ProfileHistoryService.Entry::userId).toList());
        return out.stream()
                .map(e -> new ProfileHistoryService.Entry(e.id(), e.category(), e.eventType(), e.performedAt(), e.userId(),
                        e.userId() == null ? null : names.get(e.userId()), e.reference(), e.comment(), e.changes()))
                .toList();
    }
}
