package com.daf360.rh.mission;

import com.daf360.rh.repository.MissionExpenseLineRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Batch lookups behind the mission screens: user names, country labels, expense totals.
 * Every list is sent {@value #CHUNK} ids at a time — SQL Server refuses a statement with more
 * than 2 100 parameters, and a country-wide mission list can reference more ids than that.
 */
@Component
@RequiredArgsConstructor
public class MissionLookups {

    static final int CHUNK = 1000;

    private final JdbcTemplate jdbcTemplate;
    private final MissionExpenseLineRepository lineRepo;

    /** A user, with the face of their employee profile (none for an account without profile). */
    public record UserRow(Long id, String fullName, String roleName, Long paysId,
                          Long profileId, String photoUrl, String gender) {
        public UserRow(Long id, String fullName, String roleName, Long paysId) {
            this(id, fullName, roleName, paysId, null, null, null);
        }
    }

    /** id → name / role / pays of a batch of users. */
    public Map<Long, UserRow> users(Collection<Long> userIds) {
        Map<Long, UserRow> byId = new LinkedHashMap<>();
        for (List<Long> chunk : chunks(userIds)) {
            jdbcTemplate.query(
                    "SELECT u.id, u.fullName, u.pays_id, r.frenchName AS role_name, "
                            + "ep.id AS profile_id, ep.photo_url, ep.gender "
                            + "FROM Users u LEFT JOIN Roles r ON r.id = u.role_id "
                            + "OUTER APPLY (SELECT TOP 1 p.id, p.photo_url, p.gender FROM employee_profiles p "
                            + "             WHERE p.user_id = u.id ORDER BY p.id DESC) ep "
                            + "WHERE u.id IN (" + placeholders(chunk) + ")",
                    (RowCallbackHandler) rs -> byId.put(rs.getLong("id"), new UserRow(rs.getLong("id"),
                            rs.getString("fullName"), rs.getString("role_name"), rs.getObject("pays_id", Long.class),
                            rs.getObject("profile_id", Long.class), rs.getString("photo_url"), rs.getString("gender"))),
                    chunk.toArray());
        }
        return byId;
    }

    /** id → French label of the pays table. */
    public Map<Long, String> paysNames(Collection<Long> paysIds) {
        Map<Long, String> byId = new HashMap<>();
        for (List<Long> chunk : chunks(paysIds)) {
            jdbcTemplate.query("SELECT id, french_label FROM pays WHERE id IN (" + placeholders(chunk) + ")",
                    (RowCallbackHandler) rs -> byId.put(rs.getLong("id"), rs.getString("french_label")),
                    chunk.toArray());
        }
        return byId;
    }

    /** missionId → SUM(amount) of its expense lines; missions without lines are absent. */
    public Map<Long, BigDecimal> expenseTotals(Collection<Long> missionIds) {
        Map<Long, BigDecimal> totals = new HashMap<>();
        for (List<Long> chunk : chunks(missionIds)) {
            for (MissionExpenseLineRepository.MissionTotal t : lineRepo.sumAmountByMissionIds(chunk)) {
                if (t.getTotal() != null) totals.put(t.getMissionId(), t.getTotal());
            }
        }
        return totals;
    }

    public static String nameOf(Map<Long, UserRow> users, Long id) {
        if (id == null || users == null) return null;
        UserRow row = users.get(id);
        return row == null ? null : row.fullName();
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
