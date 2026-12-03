package com.daf360.rh.history;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Reads the action log ({@code audit_log}) for an « Activité » panel: the lines of one entity
 * type (optionally one id), whichever column set the database carries, and their values as
 * before → after changes — JSON {field: value} on both sides (current writers), or the older
 * "k=v; k=v" facts.
 */
@Component
@RequiredArgsConstructor
public class AuditActivityReader {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate   jdbc;
    private final HistorySupport support;

    public record Row(long id, String action, String entityId, Long userId, String oldV, String newV,
                      OffsetDateTime at) {}

    /** Newest first, at most {@code max} lines. */
    public List<Row> rows(Collection<String> entityTypes, String entityId, int max) {
        String uid = support.auditCol("al", "userId", "user_id", "NVARCHAR(50)");
        String et  = support.auditCol("al", "entityType", "entity_type", "NVARCHAR(100)");
        String eid = support.auditCol("al", "entityId", "entity_id", "NVARCHAR(100)");
        String ov  = support.auditCol("al", "oldValue", "old_value", "NVARCHAR(MAX)");
        String nv  = support.auditCol("al", "newValue", "new_value", "NVARCHAR(MAX)");
        String types = entityTypes.stream().map(t -> "'" + t.replace("'", "''") + "'").collect(Collectors.joining(","));
        String sql = "SELECT TOP " + max + " al.id, al.action, " + eid + " AS eid, " + uid + " AS actor, "
                + ov + " AS old_v, " + nv + " AS new_v, al.[timestamp] AS at FROM [dbo].[audit_log] al"
                + " WHERE " + et + " IN (" + types + ")" + (entityId != null ? " AND " + eid + " = ?" : "")
                + " ORDER BY al.[timestamp] DESC, al.id DESC";
        Object[] args = entityId != null ? new Object[]{entityId} : new Object[0];
        return jdbc.query(sql, (rs, i) -> new Row(rs.getLong("id"), rs.getString("action"), rs.getString("eid"),
                parseUser(rs.getString("actor")), rs.getString("old_v"), rs.getString("new_v"),
                rs.getObject("at", OffsetDateTime.class)), args);
    }

    /** Fields that differ between the two sides, in the order the after side lists them. */
    public List<ProfileHistoryService.Change> changes(String oldV, String newV, Set<String> hidden) {
        Map<String, String> before = values(oldV);
        Map<String, String> after  = values(newV);
        Set<String> keys = new LinkedHashSet<>(after.keySet());
        keys.addAll(before.keySet());
        List<ProfileHistoryService.Change> out = new ArrayList<>();
        for (String k : keys) {
            if ("text".equals(k) || hidden.contains(k)) continue;
            String b = before.get(k);
            String a = after.get(k);
            if (!Objects.equals(b, a)) out.add(new ProfileHistoryService.Change(k, b, a));
        }
        return out;
    }

    /** Free text of a "k=v" line (what precedes its first key); null for JSON. */
    public String comment(String newV) {
        if (isJson(newV)) return null;
        return HistorySupport.facts(newV).get("text");
    }

    public Map<String, String> values(String raw) {
        if (raw == null || raw.isBlank()) return Map.of();
        if (isJson(raw)) {
            try {
                Map<String, Object> m = JSON.readValue(raw, new TypeReference<LinkedHashMap<String, Object>>() {});
                Map<String, String> out = new LinkedHashMap<>();
                m.forEach((k, v) -> out.put(k, v == null || "null".equals(String.valueOf(v)) ? null : String.valueOf(v)));
                return out;
            } catch (Exception e) {
                return Map.of();
            }
        }
        return HistorySupport.facts(raw);
    }

    public Map<Long, String> names(Collection<Long> ids) {
        Set<Long> set = ids.stream().filter(Objects::nonNull).collect(Collectors.toSet());
        return set.isEmpty() ? Map.of() : support.userNames(set);
    }

    public static boolean isJson(String v) {
        return v != null && v.trim().startsWith("{");
    }

    public static Long parseUser(String actor) {
        if (actor == null) return null;
        try {
            long id = Long.parseLong(actor.trim());
            return id == 0 ? null : id;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
