package com.daf360.rh.controller;

import com.daf360.rh.config.AppProperties;
import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.domain.enums.LeaveCategory;
import com.daf360.rh.dto.regime.LateRuleDto;
import com.daf360.rh.dto.regime.ResolvedRegimeDto;
import com.daf360.rh.repository.EmployeeProfileRepository;
import com.daf360.rh.service.LateRuleService;
import com.daf360.rh.service.RegimeResolutionService;
import com.daf360.rh.service.WorkingDayCalculator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Date;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Everything RH knows that says what a day of pointage was SUPPOSED to be, for several
 * employees over a period — read by log-service's « Historique total ».
 *
 * <ul>
 *   <li>per country: rest days, named public holidays;</li>
 *   <li>the régimes met, with the breaks to deduct and their lateness rules with dates;</li>
 *   <li>per employee: which régime applied on which days, approved leave, approved
 *       autorisations, hire date and agreed last working day.</li>
 * </ul>
 *
 * Only APPROVED (VALIDE) requests: a pending or refused one changes nothing to the day.
 *
 * Service-to-service (X-Internal-Key, fails closed). log-service has already checked that its
 * caller may read these people, against POINTAGE_VIEW_ALL_HISTORY and their country scope.
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class InternalPointageCalendarController {

    private static final String HEADER = "X-Internal-Key";
    private static final int MAX_USERS = 200;
    private static final int MAX_DAYS = 400;

    private final EmployeeProfileRepository profileRepo;
    private final RegimeResolutionService regimeResolution;
    private final WorkingDayCalculator calendar;
    private final LateRuleService lateRules;
    private final JdbcTemplate jdbcTemplate;
    private final AppProperties appProperties;

    public record PointageCalendar(List<Country> countries, List<Regime> regimes, List<Employee> employees) {}

    /** {@code defaultLateLevels}: the levels of a day no rule of its régime covers. */
    public record Country(Long paysId, List<String> weekendDays, List<HolidayItem> holidays,
                          List<LateRuleDto.LateLevelDto> defaultLateLevels) {}

    public record HolidayItem(LocalDate date, String labelFr, String labelEn) {}

    /** {@code breaks} holds only the deductible windows; {@code breakMinutes} is set only for a régime without timed breaks. {@code lateRules} never overlap. */
    public record Regime(Long id, String label, String start, String end, Double hoursPerDay,
                         Integer breakMinutes, String timezone, List<Break> breaks, List<LateRuleDto> lateRules) {}

    public record Break(String start, String end, String appliesToDays) {}

    public record Employee(Long userId, Long paysId, LocalDate hireDate, LocalDate exitDate,
                           List<RegimeResolutionService.RegimeSpan> regimeSpans,
                           List<Leave> leaves, List<Autorisation> autorisations) {}

    public record Leave(LocalDate from, LocalDate to, String category, String labelFr, String labelEn) {}

    public record Autorisation(LocalDate date, String start, String end) {}

    /**
     * GET /api/hr/internal/pointage-calendar?userIds=1,2&from=YYYY-MM-DD&to=YYYY-MM-DD
     * A user without an HR profile is simply absent from {@code employees}.
     */
    @GetMapping("/api/hr/internal/pointage-calendar")
    @Transactional(readOnly = true)
    public PointageCalendar pointageCalendar(
            @RequestParam List<Long> userIds,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestHeader(value = HEADER, required = false) String key) {

        requireInternalKey(key);
        if (to.isBefore(from) || from.plusDays(MAX_DAYS).isBefore(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "from/to must be ordered and at most " + MAX_DAYS + " days apart");
        }
        List<Long> ids = userIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.size() > MAX_USERS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "at most " + MAX_USERS + " users");
        }
        if (ids.isEmpty()) return new PointageCalendar(List.of(), List.of(), List.of());

        List<EmployeeProfile> profiles = profileRepo.findByUserIdIn(ids);
        if (profiles.isEmpty()) return new PointageCalendar(List.of(), List.of(), List.of());

        Map<Long, Long> roles = rolesOf(ids);
        Map<Long, LocalDate> exits = exitDates(profiles.stream().map(EmployeeProfile::getId).toList());
        Map<Long, List<Leave>> leaves = leaves(ids, from, to);
        Map<Long, List<Autorisation>> autorisations = autorisations(ids, from, to);

        Map<Long, List<EmployeeProfile>> byPays = profiles.stream()
                .filter(p -> p.getPaysId() != null)
                .collect(Collectors.groupingBy(EmployeeProfile::getPaysId, LinkedHashMap::new, Collectors.toList()));

        List<Country> countries = new ArrayList<>();
        Map<Long, Regime> regimes = new LinkedHashMap<>();
        List<Employee> employees = new ArrayList<>();
        byPays.forEach((paysId, people) -> {
            countries.add(country(paysId, from, to));
            RegimeResolutionService.RegimeTimelines lines =
                    regimeResolution.resolveTimelines(paysId, people, roles, from, to);
            Map<Long, List<LateRuleDto>> late = lateRules.rulesOf(lines.regimes().keySet()).stream()
                    .collect(Collectors.groupingBy(LateRuleDto::regimeId));
            lines.regimes().values().forEach(r -> regimes.putIfAbsent(r.getRegimeId(),
                    regime(r, late.getOrDefault(r.getRegimeId(), List.of()))));
            for (EmployeeProfile p : people) {
                employees.add(new Employee(p.getUserId(), paysId, p.getHireDate(), exits.get(p.getId()),
                        lines.byProfile().getOrDefault(p.getId(), List.of()),
                        leaves.getOrDefault(p.getUserId(), List.of()),
                        autorisations.getOrDefault(p.getUserId(), List.of())));
            }
        });
        return new PointageCalendar(countries, new ArrayList<>(regimes.values()), employees);
    }

    private Country country(Long paysId, LocalDate from, LocalDate to) {
        Map<String, String> fr = calendar.holidayNames(paysId, from, to, "fr");
        Map<String, String> en = calendar.holidayNames(paysId, from, to, "en");
        return new Country(paysId,
                calendar.weekendFor(paysId).stream().map(DayOfWeek::name).toList(),
                fr.entrySet().stream()
                        .map(e -> new HolidayItem(LocalDate.parse(e.getKey()), e.getValue(), en.get(e.getKey())))
                        .toList(),
                LateRuleService.DEFAULT_LEVELS);
    }

    private static Regime regime(ResolvedRegimeDto r, List<LateRuleDto> late) {
        List<Break> breaks = r.getBreaks() == null ? List.of() : r.getBreaks().stream()
                .filter(b -> !"OPTIONAL".equals(b.getDeductionType()))
                .map(b -> new Break(b.getStart(), b.getEnd(), b.getAppliesToDays()))
                .toList();
        // A régime whose timed breaks are all optional deducts nothing: its length must not
        // come back through the fallback.
        boolean timed = r.getBreaks() != null && !r.getBreaks().isEmpty();
        return new Regime(r.getRegimeId(), r.getRegimeLabelFr(), r.getHeureDebut(), r.getHeureFin(),
                r.getHeuresJour(), timed ? null : r.getBreakDurationMin(), r.getTimezone(), breaks, late);
    }

    private Map<Long, Long> rolesOf(List<Long> userIds) {
        Map<Long, Long> out = new HashMap<>();
        jdbcTemplate.query("SELECT id, role_id FROM [dbo].[Users] WHERE id IN (" + marks(userIds) + ")",
                rs -> {
                    long role = rs.getLong("role_id");
                    Long roleId = rs.wasNull() ? null : role;
                    out.put(rs.getLong("id"), roleId);
                },
                userIds.toArray());
        return out;
    }

    /** Agreed last working day of the latest non-cancelled offboarding (same rule as payroll inputs). */
    private Map<Long, LocalDate> exitDates(List<Long> profileIds) {
        Map<Long, LocalDate> out = new HashMap<>();
        jdbcTemplate.query("""
                SELECT employee_profile_id, MAX(last_working_day) AS last_day
                FROM   [dbo].[offboarding_workflow_instances]
                WHERE  status <> 'CANCELLED' AND last_working_day IS NOT NULL
                  AND  employee_profile_id IN (%s)
                GROUP BY employee_profile_id
                """.formatted(marks(profileIds)),
                rs -> { out.put(rs.getLong("employee_profile_id"), rs.getDate("last_day").toLocalDate()); },
                profileIds.toArray());
        return out;
    }

    private Map<Long, List<Leave>> leaves(List<Long> userIds, LocalDate from, LocalDate to) {
        Map<Long, List<Leave>> out = new HashMap<>();
        jdbcTemplate.query("""
                SELECT a.collaborateur_id, a.type, a.category, a.date_debut, a.date_fin, t.label_fr, t.label_en
                FROM   [dbo].[absences] a
                LEFT JOIN [dbo].[AbsenceTypes] t ON t.code = a.type
                WHERE  a.etat_demande = 'VALIDE'
                  AND  a.collaborateur_id IN (%s)
                  AND  a.date_debut <= ? AND a.date_fin >= ?
                ORDER BY a.date_debut
                """.formatted(marks(userIds)), rs -> {
            String code = rs.getString("type");
            String fr = rs.getString("label_fr");
            String en = rs.getString("label_en");
            out.computeIfAbsent(rs.getLong("collaborateur_id"), k -> new ArrayList<>()).add(new Leave(
                    rs.getDate("date_debut").toLocalDate(), rs.getDate("date_fin").toLocalDate(),
                    LeaveCategory.valueOf(rs.getString("category")).name(),
                    fr != null ? fr : code, en != null ? en : code));
        }, params(userIds, Date.valueOf(to), Date.valueOf(from)));
        return out;
    }

    private Map<Long, List<Autorisation>> autorisations(List<Long> userIds, LocalDate from, LocalDate to) {
        Map<Long, List<Autorisation>> out = new HashMap<>();
        jdbcTemplate.query("""
                SELECT a.collaborateur_id, a.date_autorisation,
                       CONVERT(CHAR(5), a.start_time, 108) AS start_at, CONVERT(CHAR(5), a.end_time, 108) AS end_at
                FROM   [dbo].[autorisations] a
                WHERE  a.etat_demande = 'VALIDE'
                  AND  a.collaborateur_id IN (%s)
                  AND  a.date_autorisation BETWEEN ? AND ?
                ORDER BY a.date_autorisation, a.start_time
                """.formatted(marks(userIds)), rs -> {
            out.computeIfAbsent(rs.getLong("collaborateur_id"), k -> new ArrayList<>()).add(new Autorisation(
                    rs.getDate("date_autorisation").toLocalDate(), rs.getString("start_at"), rs.getString("end_at")));
        }, params(userIds, Date.valueOf(from), Date.valueOf(to)));
        return out;
    }

    private static String marks(List<Long> ids) {
        return ids.stream().map(i -> "?").collect(Collectors.joining(","));
    }

    /** The ids of the IN list, then the two dates. */
    private static Object[] params(List<Long> ids, Object a, Object b) {
        List<Object> out = new ArrayList<>(ids);
        out.add(a);
        out.add(b);
        return out.toArray();
    }

    private void requireInternalKey(String provided) {
        String expected = appProperties.getInternalApiKey();
        if (expected == null || expected.isBlank()) {
            log.warn("Internal API called but app.internal-api-key is not configured — denying.");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Internal API disabled");
        }
        byte[] x = expected.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] y = provided == null ? new byte[0] : provided.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (!java.security.MessageDigest.isEqual(x, y)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Invalid internal key");
        }
    }
}
