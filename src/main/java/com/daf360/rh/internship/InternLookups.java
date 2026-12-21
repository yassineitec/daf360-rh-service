package com.daf360.rh.internship;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Libellés en lots pour les écrans stages : noms d'utilisateurs, valeurs de liste, départements, pays.
 * Chaque liste part par {@value #CHUNK} identifiants (SQL Server refuse plus de 2 100 paramètres) —
 * même principe que MissionLookups, sans dépendre du paquet mission.
 */
@Component
@RequiredArgsConstructor
public class InternLookups {

    static final int CHUNK = 1000;

    private final JdbcTemplate jdbc;

    /** id → nom affichable d'un utilisateur. */
    public Map<Long, String> userNames(Collection<Long> ids) {
        return labels("SELECT id, COALESCE(fullName, username, email) AS label FROM Users WHERE id IN (", ids);
    }

    /** Fiche collaborateur (employee_profiles.id) d'un compte, ou null. */
    public Long profileIdOfUser(Long userId) {
        if (userId == null) return null;
        List<Long> ids = jdbc.queryForList("SELECT TOP 1 id FROM employee_profiles WHERE user_id = ? AND (deleted = 0 OR deleted IS NULL)", Long.class, userId);
        return ids.isEmpty() ? null : ids.get(0);
    }

    /** id → libellé français d'une valeur de liste paramétrable. */
    public Map<Long, String> listLabels(Collection<Long> ids) {
        return labels("SELECT id, label_fr AS label FROM configurable_list_values WHERE id IN (", ids);
    }

    /** id → libellé français d'un département. */
    public Map<Long, String> departmentLabels(Collection<Long> ids) {
        return labels("SELECT id, label_fr AS label FROM departments WHERE id IN (", ids);
    }

    /** id → libellé français d'un pays. */
    public Map<Long, String> paysNames(Collection<Long> ids) {
        return labels("SELECT id, french_label AS label FROM pays WHERE id IN (", ids);
    }

    private Map<Long, String> labels(String sqlPrefix, Collection<Long> ids) {
        Map<Long, String> byId = new HashMap<>();
        for (List<Long> chunk : chunks(ids)) {
            jdbc.query(sqlPrefix + placeholders(chunk) + ")",
                    (RowCallbackHandler) rs -> byId.put(rs.getLong("id"), rs.getString("label")),
                    chunk.toArray());
        }
        return byId;
    }

    static List<List<Long>> chunks(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        List<Long> all = ids.stream().filter(Objects::nonNull).distinct().toList();
        List<List<Long>> out = new ArrayList<>();
        for (int i = 0; i < all.size(); i += CHUNK) out.add(all.subList(i, Math.min(i + CHUNK, all.size())));
        return out;
    }

    private static String placeholders(List<Long> chunk) {
        return chunk.stream().map(id -> "?").collect(Collectors.joining(","));
    }
}
