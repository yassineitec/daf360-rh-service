package com.daf360.rh.mission;

import com.daf360.rh.domain.Mission;
import com.daf360.rh.domain.MissionChange;
import com.daf360.rh.domain.MissionExpenseLine;
import com.daf360.rh.domain.MissionStatusHistory;
import com.daf360.rh.domain.enums.MissionExpenseStatus;
import com.daf360.rh.dto.mission.*;
import com.daf360.rh.repository.MissionChangeRepository;
import com.daf360.rh.repository.MissionExpenseLineRepository;
import com.daf360.rh.repository.MissionStatusHistoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Mission → DTO. Batch-resolves the user names (Users) and the country labels (pays) in one
 * query each, and the expense totals in one query for a whole list — the queues are the hot path.
 * The detail view ({@code withDetail}) adds the status trail, the field-level changes, the
 * expense lines and the last finance refusal.
 */
@Component
@RequiredArgsConstructor
public class MissionMapper {

    /** Prefix of the history note written by a finance refusal (MissionExpenseService). */
    public static final String FINANCE_REFUSAL_PREFIX = "Refus finance";

    private final JdbcTemplate jdbcTemplate;
    private final MissionExpenseLineRepository lineRepo;
    private final MissionChangeRepository changeRepo;
    private final MissionStatusHistoryRepository historyRepo;

    public List<MissionDto> toDtos(List<Mission> missions) {
        if (missions == null || missions.isEmpty()) return List.of();
        List<Long> ids = missions.stream().map(Mission::getId).toList();
        Map<Long, BigDecimal> totals = new HashMap<>();
        for (MissionExpenseLine l : lineRepo.findByMissionIdIn(ids)) {
            if (l.getAmount() != null) totals.merge(l.getMissionId(), l.getAmount(), BigDecimal::add);
        }
        Set<Long> userIds = new LinkedHashSet<>();
        Set<Long> paysIds = new LinkedHashSet<>();
        missions.forEach(m -> collect(m, userIds, paysIds));
        Map<Long, UserRow> users = userRows(userIds);
        users.values().forEach(u -> addIfPresent(paysIds, u.paysId()));
        Map<Long, String> pays = paysNames(paysIds);
        return missions.stream().map(m -> {
            MissionDto dto = map(m, users, pays);
            dto.setExpenseTotal(m.getExpenseStatus() == null && !totals.containsKey(m.getId())
                    ? null : totals.getOrDefault(m.getId(), BigDecimal.ZERO));
            return dto;
        }).toList();
    }

    public MissionDto toDto(Mission m, boolean withDetail) {
        List<MissionExpenseLine> lines = lineRepo.findByMissionIdOrderByExpenseDateAscIdAsc(m.getId());
        List<MissionStatusHistory> history = withDetail ? historyRepo.findByMissionIdOrderByCreatedAtAscIdAsc(m.getId()) : List.of();
        List<MissionChange> changes = withDetail ? changeRepo.findByMissionIdOrderByCreatedAtAscIdAsc(m.getId()) : List.of();

        Set<Long> userIds = new LinkedHashSet<>();
        Set<Long> paysIds = new LinkedHashSet<>();
        collect(m, userIds, paysIds);
        history.forEach(h -> addIfPresent(userIds, h.getActorUserId()));
        changes.forEach(c -> addIfPresent(userIds, c.getActorUserId()));
        // An employee changed on a pending mission: show names, not ids.
        changes.stream().filter(c -> "employeeUserId".equals(c.getField())).forEach(c -> {
            addIfPresent(userIds, parseLong(c.getOldValue()), parseLong(c.getNewValue()));
        });
        changes.stream().filter(c -> "destinationPaysId".equals(c.getField())).forEach(c -> {
            addIfPresent(paysIds, parseLong(c.getOldValue()), parseLong(c.getNewValue()));
        });
        Map<Long, UserRow> users = userRows(userIds);
        users.values().forEach(u -> addIfPresent(paysIds, u.paysId()));
        Map<Long, String> pays = paysNames(paysIds);

        MissionDto dto = map(m, users, pays);
        BigDecimal total = lines.stream().map(MissionExpenseLine::getAmount).filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        dto.setExpenseTotal(m.getExpenseStatus() == null && lines.isEmpty() ? null : total);

        if (withDetail) {
            dto.setExpenseLines(lines.stream().map(MissionMapper::lineDto).toList());
            dto.setHistory(history.stream().map(h -> {
                MissionHistoryEntryDto e = new MissionHistoryEntryDto();
                e.setId(h.getId());
                e.setKind(h.getKind());
                e.setFromStatus(h.getFromStatus());
                e.setToStatus(h.getToStatus());
                e.setActorUserId(h.getActorUserId());
                e.setActorName(nameOf(users, h.getActorUserId()));
                e.setNotes(h.getNotes());
                e.setCreatedAt(h.getCreatedAt());
                return e;
            }).toList());
            dto.setChanges(changes.stream().map(c -> {
                MissionChangeDto d = new MissionChangeDto();
                d.setId(c.getId());
                d.setField(c.getField());
                d.setOldValue(displayValue(c.getField(), c.getOldValue(), users, pays));
                d.setNewValue(displayValue(c.getField(), c.getNewValue(), users, pays));
                d.setActorUserId(c.getActorUserId());
                d.setActorName(nameOf(users, c.getActorUserId()));
                d.setCreatedAt(c.getCreatedAt());
                return d;
            }).toList());
            dto.setLastFinanceRefusal(lastFinanceRefusal(history));
        }
        return dto;
    }

    /**
     * Self-Service view (§7 « aucun montant ») — the employee reads the mission, never its
     * expenses or the finance decision. Shared by /my and /my/{id} so they cannot drift.
     */
    public static MissionDto toEmployeeView(MissionDto dto) {
        if (dto == null) return null;
        dto.setExpenseStatus(null);
        dto.setExpenseCurrency(null);
        dto.setExpenseTotal(null);
        dto.setExpenseLines(null);
        dto.setExpenseSubmittedBy(null);
        dto.setExpenseSubmittedByName(null);
        dto.setExpenseSubmittedAt(null);
        dto.setLastFinanceRefusal(null);
        dto.setFinanceDecidedBy(null);
        dto.setFinanceDecidedByName(null);
        dto.setFinanceDecidedAt(null);
        dto.setFinanceNotes(null);
        return dto;
    }

    /** Calendar events, names and destinations resolved in batch. */
    public List<MissionCalendarEventDto> toEvents(List<Mission> missions) {
        if (missions == null || missions.isEmpty()) return List.of();
        Set<Long> userIds = new LinkedHashSet<>();
        Set<Long> paysIds = new LinkedHashSet<>();
        missions.forEach(m -> {
            addIfPresent(userIds, m.getEmployeeUserId());
            addIfPresent(paysIds, m.getDestinationPaysId());
        });
        Map<Long, UserRow> users = userRows(userIds);
        Map<Long, String> pays = paysNames(paysIds);
        return missions.stream().map(m -> {
            MissionCalendarEventDto e = new MissionCalendarEventDto();
            e.setId(m.getId());
            e.setTitle(m.getTitle());
            e.setStartDate(m.getStartDate());
            e.setEndDate(m.getEndDate());
            e.setScope(m.getScope());
            e.setStatus(m.getStatus());
            e.setCity(m.getCity());
            e.setCountryLabel(m.getCountryLabel());
            e.setDestinationLabel(destinationLabel(m, pays));
            e.setEmployeeUserId(m.getEmployeeUserId());
            e.setEmployeeName(nameOf(users, m.getEmployeeUserId()));
            return e;
        }).toList();
    }

    /** « Ville, Pays » — the free-text country wins, else the label of destination_pays_id. */
    public static String destinationLabel(Mission m, Map<Long, String> paysNames) {
        String country = StringUtils.hasText(m.getCountryLabel()) ? m.getCountryLabel().trim()
                : (m.getDestinationPaysId() == null ? null : paysNames.get(m.getDestinationPaysId()));
        String joined = Arrays.stream(new String[]{m.getCity(), country})
                .filter(StringUtils::hasText).map(String::trim).collect(Collectors.joining(", "));
        return joined.isEmpty() ? null : joined;
    }

    /** id → French label of the pays table, in one query. */
    public Map<Long, String> paysNames(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) return Map.of();
        String placeholders = ids.stream().map(id -> "?").collect(Collectors.joining(","));
        Map<Long, String> byId = new HashMap<>();
        jdbcTemplate.query("SELECT id, french_label FROM pays WHERE id IN (" + placeholders + ")",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> byId.put(rs.getLong("id"), rs.getString("french_label")),
                ids.toArray());
        return byId;
    }

    // ── internals ─────────────────────────────────────────────────────────────

    private MissionDto map(Mission m, Map<Long, UserRow> users, Map<Long, String> pays) {
        MissionDto dto = new MissionDto();
        dto.setId(m.getId());
        dto.setPaysId(m.getPaysId());
        UserRow employee = users.get(m.getEmployeeUserId());
        dto.setEmployeeUserId(m.getEmployeeUserId());
        dto.setEmployeeName(employee == null ? null : employee.fullName());
        dto.setEmployeeRoleName(employee == null ? null : employee.roleName());
        Long homePays = employee != null && employee.paysId() != null ? employee.paysId() : m.getPaysId();
        dto.setEmployeePaysName(homePays == null ? null : pays.get(homePays));

        dto.setCreatedBy(m.getCreatedBy());
        dto.setCreatedByName(nameOf(users, m.getCreatedBy()));

        dto.setTitle(m.getTitle());
        dto.setDetails(m.getDetails());
        dto.setStartDate(m.getStartDate());
        dto.setEndDate(m.getEndDate());
        if (m.getStartDate() != null && m.getEndDate() != null) {
            dto.setDurationDays((int) ChronoUnit.DAYS.between(m.getStartDate(), m.getEndDate()) + 1);
        }
        dto.setScope(m.getScope());
        dto.setDestinationPaysId(m.getDestinationPaysId());
        dto.setCountryLabel(m.getCountryLabel());
        dto.setCity(m.getCity());
        dto.setDestinationLabel(destinationLabel(m, pays));

        dto.setStatus(m.getStatus());
        dto.setDecidedBy(m.getDecidedBy());
        dto.setDecidedByName(nameOf(users, m.getDecidedBy()));
        dto.setDecidedAt(m.getDecidedAt());
        dto.setDecisionReason(m.getDecisionReason());

        dto.setExpenseStatus(m.getExpenseStatus());
        dto.setExpenseCurrency(m.getExpenseCurrency());
        dto.setExpenseSubmittedBy(m.getExpenseSubmittedBy());
        dto.setExpenseSubmittedByName(nameOf(users, m.getExpenseSubmittedBy()));
        dto.setExpenseSubmittedAt(m.getExpenseSubmittedAt());

        dto.setFinanceDecidedBy(m.getFinanceDecidedBy());
        dto.setFinanceDecidedByName(nameOf(users, m.getFinanceDecidedBy()));
        dto.setFinanceDecidedAt(m.getFinanceDecidedAt());
        dto.setFinanceNotes(m.getFinanceNotes());

        dto.setCreatedAt(m.getCreatedAt());
        dto.setUpdatedAt(m.getUpdatedAt());
        return dto;
    }

    private static void collect(Mission m, Set<Long> userIds, Set<Long> paysIds) {
        addIfPresent(userIds, m.getEmployeeUserId(), m.getCreatedBy(), m.getDecidedBy(),
                m.getExpenseSubmittedBy(), m.getFinanceDecidedBy());
        addIfPresent(paysIds, m.getPaysId(), m.getDestinationPaysId());
    }

    private static MissionExpenseLineDto lineDto(MissionExpenseLine l) {
        MissionExpenseLineDto d = new MissionExpenseLineDto();
        d.setId(l.getId());
        d.setCategory(l.getCategory());
        d.setDescription(l.getDescription());
        d.setAmount(l.getAmount());
        d.setExpenseDate(l.getExpenseDate());
        d.setComment(l.getComment());
        d.setAttachmentName(l.getAttachmentName());
        d.setHasAttachment(l.getAttachmentPath() != null);
        return d;
    }

    /** Last EXPENSES PENDING_FINANCE → DRAFT entry written by a finance refusal (not by a postponement). */
    private static String lastFinanceRefusal(List<MissionStatusHistory> history) {
        String found = null;
        for (MissionStatusHistory h : history) {
            if (MissionHistoryWriter.KIND_EXPENSES.equals(h.getKind())
                    && MissionExpenseStatus.PENDING_FINANCE.name().equals(h.getFromStatus())
                    && MissionExpenseStatus.DRAFT.name().equals(h.getToStatus())
                    && h.getActorUserId() != null
                    && h.getNotes() != null && h.getNotes().startsWith(FINANCE_REFUSAL_PREFIX)) {
                String n = h.getNotes().substring(FINANCE_REFUSAL_PREFIX.length()).trim();
                if (n.startsWith("—")) n = n.substring(1).trim();
                found = n.isEmpty() ? h.getNotes() : n;
            }
        }
        return found;
    }

    private static String displayValue(String field, String raw, Map<Long, UserRow> users, Map<Long, String> pays) {
        if (raw == null) return null;
        if ("employeeUserId".equals(field)) {
            String n = nameOf(users, parseLong(raw));
            return n == null ? raw : n;
        }
        if ("destinationPaysId".equals(field)) {
            Long id = parseLong(raw);
            String n = id == null ? null : pays.get(id);
            return n == null ? raw : n;
        }
        return raw;
    }

    private static Long parseLong(String v) {
        if (v == null) return null;
        try { return Long.valueOf(v.trim()); } catch (NumberFormatException e) { return null; }
    }

    // ── Users lookup ──────────────────────────────────────────────────────────

    public record UserRow(Long id, String fullName, String roleName, Long paysId) {}

    /** id → name/role/pays for a batch of users, in one query. */
    public Map<Long, UserRow> userRows(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) return Map.of();
        String placeholders = userIds.stream().map(id -> "?").collect(Collectors.joining(","));
        List<UserRow> rows = jdbcTemplate.query(
                "SELECT u.id, u.fullName, u.pays_id, r.frenchName AS role_name "
                        + "FROM Users u LEFT JOIN Roles r ON r.id = u.role_id "
                        + "WHERE u.id IN (" + placeholders + ")",
                (rs, rn) -> new UserRow(rs.getLong("id"), rs.getString("fullName"),
                        rs.getString("role_name"), rs.getObject("pays_id", Long.class)),
                userIds.toArray());
        Map<Long, UserRow> byId = new LinkedHashMap<>();
        if (rows != null) rows.forEach(u -> byId.put(u.id(), u));
        return byId;
    }

    public static String nameOf(Map<Long, UserRow> users, Long id) {
        if (id == null) return null;
        UserRow row = users.get(id);
        return row == null ? null : row.fullName();
    }

    private static void addIfPresent(Set<Long> target, Long... ids) {
        for (Long id : ids) if (id != null) target.add(id);
    }
}
