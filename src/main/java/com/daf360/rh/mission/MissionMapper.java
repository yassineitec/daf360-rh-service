package com.daf360.rh.mission;

import com.daf360.rh.domain.Mission;
import com.daf360.rh.domain.MissionChange;
import com.daf360.rh.domain.MissionExpenseLine;
import com.daf360.rh.domain.MissionStatusHistory;
import com.daf360.rh.domain.enums.MissionExpenseStatus;
import com.daf360.rh.domain.enums.MissionStatus;
import com.daf360.rh.dto.mission.*;
import com.daf360.rh.repository.MissionChangeRepository;
import com.daf360.rh.domain.MissionExpenseCategory;
import com.daf360.rh.domain.MissionExpenseSubcategory;
import com.daf360.rh.repository.MissionExpenseLineRepository;
import com.daf360.rh.repository.MissionStatusHistoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

import com.daf360.rh.mission.MissionLookups.UserRow;

/**
 * Mission → DTO. Only maps: names, country labels and expense totals come in batch from
 * {@link MissionLookups} (chunked for SQL Server's parameter limit). The detail view
 * ({@code withDetail}) adds the status trail, the field-level changes, the expense lines and
 * the last finance refusal; it is the only path that reads the lines themselves.
 */
@Component
@RequiredArgsConstructor
public class MissionMapper {

    /** Prefix of the history note written by a finance refusal (MissionExpenseService). */
    public static final String FINANCE_REFUSAL_PREFIX = "Refus finance";

    private final MissionLookups lookups;
    private final MissionExpenseLineRepository lineRepo;
    private final MissionExpenseTypeService expenseTypes;
    private final MissionChangeRepository changeRepo;
    private final MissionStatusHistoryRepository historyRepo;

    public List<MissionDto> toDtos(List<Mission> missions) {
        if (missions == null || missions.isEmpty()) return List.of();
        Map<Long, BigDecimal> totals = lookups.expenseTotals(missions.stream().map(Mission::getId).toList());
        List<MissionDto> out = mapAll(missions);
        for (int i = 0; i < missions.size(); i++) {
            Mission m = missions.get(i);
            out.get(i).setExpenseTotal(total(m, totals.get(m.getId())));
        }
        return out;
    }

    /** Self-Service list (§7): no expense data at all — totals and lines are not even read. */
    public List<MissionDto> toEmployeeDtos(List<Mission> missions) {
        if (missions == null || missions.isEmpty()) return List.of();
        return mapAll(missions).stream().map(MissionMapper::toEmployeeView).toList();
    }

    /** Self-Service detail (§7): same as {@link #toEmployeeDtos}. */
    public MissionDto toEmployeeDto(Mission m) {
        return toEmployeeDtos(List.of(m)).get(0);
    }

    private List<MissionDto> mapAll(List<Mission> missions) {
        Set<Long> userIds = new LinkedHashSet<>();
        Set<Long> paysIds = new LinkedHashSet<>();
        missions.forEach(m -> collect(m, userIds, paysIds));
        Map<Long, UserRow> users = lookups.users(userIds);
        users.values().forEach(u -> addIfPresent(paysIds, u.paysId()));
        Map<Long, String> pays = lookups.paysNames(paysIds);
        return new ArrayList<>(missions.stream().map(m -> map(m, users, pays)).toList());
    }

    /** NULL = « Non saisis » (no expense status and no line). */
    private static BigDecimal total(Mission m, BigDecimal sum) {
        if (m.getExpenseStatus() == null && sum == null) return null;
        return sum == null ? BigDecimal.ZERO : sum;
    }

    public MissionDto toDto(Mission m, boolean withDetail) {
        if (!withDetail) return toDtos(List.of(m)).get(0);
        List<MissionExpenseLine> lines = lineRepo.findByMissionIdOrderByExpenseDateAscIdAsc(m.getId());
        List<MissionStatusHistory> history = historyRepo.findByMissionIdOrderByCreatedAtAscIdAsc(m.getId());
        List<MissionChange> changes = changeRepo.findByMissionIdOrderByCreatedAtAscIdAsc(m.getId());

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
        Map<Long, UserRow> users = lookups.users(userIds);
        users.values().forEach(u -> addIfPresent(paysIds, u.paysId()));
        Map<Long, String> pays = lookups.paysNames(paysIds);

        MissionDto dto = map(m, users, pays);
        BigDecimal sum = lines.isEmpty() ? null : lines.stream().map(MissionExpenseLine::getAmount)
                .filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
        dto.setExpenseTotal(total(m, sum));

        {
            MissionExpenseTypeService.Catalog catalog = expenseTypes.catalog();
            dto.setExpenseLines(lines.stream()
                    .map(l -> lineDto(l, catalog.type(l.getCategory()), catalog.sub(l.getSubcategoryId()))).toList());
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
        dto.setDecisionReason(null);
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
        Map<Long, UserRow> users = lookups.users(userIds);
        Map<Long, String> pays = lookups.paysNames(paysIds);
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
            UserRow face = users.get(m.getEmployeeUserId());
            if (face != null) {
                e.setEmployeeProfileId(face.profileId());
                e.setEmployeePhotoUrl(face.photoUrl());
                e.setEmployeeGender(face.gender());
            }
            e.setPostponed(isPostponed(m));
            return e;
        }).toList();
    }

    /** Waiting for a new validation after « Reporter » (the only path back to pending with a decision). */
    public static boolean isPostponed(Mission m) {
        return m.getStatus() == MissionStatus.PENDING_VALIDATION && m.getDecidedAt() != null;
    }

    /** « Ville, Pays » — the free-text country wins, else the label of destination_pays_id. */
    public static String destinationLabel(Mission m, Map<Long, String> paysNames) {
        String country = StringUtils.hasText(m.getCountryLabel()) ? m.getCountryLabel().trim()
                : (m.getDestinationPaysId() == null ? null : paysNames.get(m.getDestinationPaysId()));
        String joined = Arrays.stream(new String[]{m.getCity(), country})
                .filter(StringUtils::hasText).map(String::trim).collect(Collectors.joining(", "));
        return joined.isEmpty() ? null : joined;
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
        dto.setEmployeeProfileId(employee == null ? null : employee.profileId());
        dto.setEmployeePhotoUrl(employee == null ? null : employee.photoUrl());
        dto.setEmployeeGender(employee == null ? null : employee.gender());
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

    private static MissionExpenseLineDto lineDto(MissionExpenseLine l, MissionExpenseCategory type, MissionExpenseSubcategory sub) {
        MissionExpenseLineDto d = new MissionExpenseLineDto();
        d.setId(l.getId());
        d.setCategory(l.getCategory());
        d.setCategoryLabelFr(type != null ? type.getLabelFr() : null);
        d.setCategoryLabelEn(type != null ? type.getLabelEn() : null);
        d.setSubcategoryId(l.getSubcategoryId());
        d.setSubcategoryLabelFr(sub != null ? sub.getLabelFr() : null);
        d.setSubcategoryLabelEn(sub != null ? sub.getLabelEn() : null);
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

    private static String nameOf(Map<Long, UserRow> users, Long id) {
        return MissionLookups.nameOf(users, id);
    }

    private static void addIfPresent(Set<Long> target, Long... ids) {
        for (Long id : ids) if (id != null) target.add(id);
    }
}
