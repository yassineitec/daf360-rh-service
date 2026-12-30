package com.daf360.rh.service;

import com.daf360.rh.domain.enums.InternshipStatus;
import com.daf360.rh.domain.enums.MeetingStatus;
import com.daf360.rh.dto.internship.*;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.internship.InternAccess;
import com.daf360.rh.internship.InternLookups;
import com.daf360.rh.internship.InternshipClock;
import com.daf360.rh.internship.InternshipStatusCalculator;
import com.daf360.rh.security.TenantService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Lectures SQL du module stages : liste des stagiaires (stage le plus récent), planning, tableau de bord,
 * « Documents et conventions ». Le statut est calculé EN SQL par la même règle que
 * InternshipStatusCalculator, avec la date du jour du pays de chaque stagiaire (InternshipClock).
 * Seuls des identifiants Long et des dates ISO sont concaténés au SQL ; tout le reste est paramétré.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class InternshipQueryService {

    private final JdbcTemplate jdbc;
    private final TenantService tenantService;
    private final InternshipClock clock;
    private final InternAccess access;
    private final HrSettingService settings;
    private final InternLookups lookups;

    private static final String PLANNING_COLUMNS = """
            SELECT s.id AS internship_id, s.reference, s.intern_id, i.matricule, i.first_name, i.last_name,
                   s.type_value_id, s.department_id, s.supervisor_user_id, s.start_date, s.end_date,
                   s.actual_end_date, s.effective_end, s.status, i.archived
            FROM s JOIN dbo.interns i ON i.id = s.intern_id
            """;

    // ── Liste ────────────────────────────────────────────────────────────────

    public List<InternListRowDto> list(InternFilter f) {
        requireRead();
        assertWindow(f.from(), f.to());
        List<Long> paysIds = pays(f.paysId());
        if (noCountry(paysIds)) return List.of();
        List<Object> p = new ArrayList<>();
        StringBuilder sql = new StringBuilder(base(todayPays(paysIds))).append("""
                SELECT i.id AS intern_id, i.matricule, i.last_name, i.first_name, i.pays_id, i.archived,
                       i.school_value_id, i.school_label, s.internship_count,
                       s.id AS internship_id, s.reference, s.type_value_id, s.department_id, s.supervisor_user_id,
                       s.start_date, s.end_date, s.actual_end_date, s.status
                FROM dbo.interns i
                JOIN s ON s.intern_id = i.id AND s.rn = 1
                WHERE 1 = 1""");
        if (paysIds != null) sql.append(" AND i.pays_id IN (").append(joinIds(paysIds)).append(")");
        if (!f.archived()) sql.append(" AND i.archived = 0");
        if (f.q() != null && !f.q().isBlank()) {
            String like = "%" + escapeLike(f.q().trim()) + "%";
            sql.append(" AND (i.last_name LIKE ? ESCAPE '\\' OR i.first_name LIKE ? ESCAPE '\\' OR i.matricule LIKE ? ESCAPE '\\'"
                     + " OR CONCAT(i.first_name, ' ', i.last_name) LIKE ? ESCAPE '\\')");
            Collections.addAll(p, like, like, like, like);
        }
        appendCommon(sql, p, f.typeIds(), f.departmentIds(), f.supervisorIds(), f.status(), f.from(), f.to());
        sql.append(" ORDER BY s.start_date DESC, i.id DESC");
        List<ListRow> rows = jdbc.query(sql.toString(), (rs, n) -> ListRow.of(rs), p.toArray());
        return toListRows(rows);
    }

    // ── Page « Profils des employés » ────────────────────────────────────────

    /**
     * Stagiaires dont le stage est En cours (statut SQL = même règle que InternshipStatusCalculator), dossiers non archivés,
     * périmètre pays ∩ drapeaux. Filtres de la page Profils qui ont un sens : nom / matricule, département (libellé, comme
     * le filtre de la page), pays. Un stagiaire n'a qu'un stage En cours (pas de chevauchement, décision V1 n° 7).
     */
    public List<InternProfileRowDto> activeProfiles(String search, String department, List<Long> requestedPays) {
        requireRead();
        List<Long> paysIds = pays(requestedPays);
        if (noCountry(paysIds)) return List.of();
        List<Object> p = new ArrayList<>();
        StringBuilder sql = new StringBuilder(base(todayPays(paysIds))).append("""
                SELECT i.id AS intern_id, i.matricule, i.first_name, i.last_name, i.pays_id, s.id AS internship_id, s.reference,
                       s.department_id, s.supervisor_user_id, s.start_date, s.end_date, s.effective_end
                FROM s
                JOIN dbo.interns i ON i.id = s.intern_id
                LEFT JOIN dbo.departments dep ON dep.id = s.department_id
                WHERE s.status = 'IN_PROGRESS' AND i.archived = 0 AND i.user_id IS NULL""");   // avec profil : dans l'annuaire (V161)
        if (paysIds != null) sql.append(" AND i.pays_id IN (").append(joinIds(paysIds)).append(")");
        if (search != null && !search.isBlank()) {
            String like = "%" + escapeLike(search.trim()) + "%";
            sql.append(" AND (i.last_name LIKE ? ESCAPE '\\' OR i.first_name LIKE ? ESCAPE '\\' OR i.matricule LIKE ? ESCAPE '\\'"
                     + " OR CONCAT(i.first_name, ' ', i.last_name) LIKE ? ESCAPE '\\')");
            Collections.addAll(p, like, like, like, like);
        }
        if (department != null && !department.isBlank()) { sql.append(" AND dep.label_fr = ?"); p.add(department.trim()); }
        sql.append(" ORDER BY i.last_name, i.first_name, i.id");
        record Row(Long internId, String matricule, String first, String last, Long paysId, Long internshipId, String reference,
                   Long departmentId, Long supervisorId, LocalDate start, LocalDate end, LocalDate effectiveEnd) {}
        List<Row> rows = jdbc.query(sql.toString(), (rs, n) -> new Row(rs.getLong("intern_id"), rs.getString("matricule"),
                rs.getString("first_name"), rs.getString("last_name"), rs.getObject("pays_id", Long.class),
                rs.getLong("internship_id"), rs.getString("reference"), rs.getObject("department_id", Long.class),
                rs.getObject("supervisor_user_id", Long.class), rs.getObject("start_date", LocalDate.class),
                rs.getObject("end_date", LocalDate.class), rs.getObject("effective_end", LocalDate.class)), p.toArray());
        Map<Long, String> depts = lookups.departmentLabels(rows.stream().map(Row::departmentId).filter(Objects::nonNull).toList());
        Map<Long, String> users = lookups.userNames(rows.stream().map(Row::supervisorId).filter(Objects::nonNull).toList());
        Map<Long, String> paysNames = lookups.paysNames(rows.stream().map(Row::paysId).filter(Objects::nonNull).toList());
        return rows.stream().map(r -> new InternProfileRowDto(r.internId(), r.matricule(), r.first(), r.last(), r.paysId(),
                get(paysNames, r.paysId()), get(depts, r.departmentId()), get(users, r.supervisorId()), r.internshipId(),
                r.reference(), r.start(), r.end(), r.effectiveEnd())).toList();
    }

    // ── Planning ─────────────────────────────────────────────────────────────

    public List<PlanningItemDto> planning(PlanningFilter f) {
        requireRead();
        assertWindow(f.from(), f.to());
        List<Long> paysIds = pays(f.paysId());
        if (noCountry(paysIds)) return List.of();
        List<Object> p = new ArrayList<>();
        StringBuilder sql = new StringBuilder(base(todayPays(paysIds))).append(PLANNING_COLUMNS).append("WHERE 1 = 1");
        if (paysIds != null) sql.append(" AND i.pays_id IN (").append(joinIds(paysIds)).append(")");
        if (!f.archived()) sql.append(" AND i.archived = 0");
        appendCommon(sql, p, f.typeIds(), f.departmentIds(), f.supervisorIds(), f.status(), f.from(), f.to());
        sql.append(" ORDER BY s.start_date, s.id");
        return planningItems(sql.toString(), p);
    }

    /**
     * Réunions de suivi des stages du planning (mêmes filtres, même périmètre pays) dont le début tombe dans
     * [from, to] — bornes élargies d'un jour pour couvrir tous les fuseaux, le front recoupe dans le fuseau du stagiaire.
     */
    public List<PlanningMeetingDto> planningMeetings(PlanningFilter f) {
        if (f.from() == null || f.to() == null) {
            throw new AppException(ErrorCode.INTERNSHIP_INVALID_PERIOD, "Période requise : « du » et « au »");
        }
        if (f.from().plusDays(62).isBefore(f.to())) {
            throw new AppException(ErrorCode.INTERNSHIP_INVALID_PERIOD, "Période trop longue (62 jours au plus)");
        }
        Map<Long, PlanningItemDto> byInternship = new LinkedHashMap<>();
        planning(f).forEach(it -> byInternship.put(it.internshipId(), it));
        if (byInternship.isEmpty()) return List.of();
        record Row(Long id, Long internshipId, int seq, OffsetDateTime startAt, OffsetDateTime endAt, boolean isFinal,
                   String status, String joinUrl, Long paysId) {}
        String sql = "SELECT m.id, m.internship_id, m.seq, m.start_at, m.end_at, m.is_final, m.status, m.join_url, i.pays_id"
                + " FROM dbo.internship_meetings m"
                + " JOIN dbo.internships t ON t.id = m.internship_id"
                + " JOIN dbo.interns i ON i.id = t.intern_id"
                + " WHERE m.internship_id IN (" + joinIds(byInternship.keySet()) + ")"
                + " AND m.start_at >= ? AND m.start_at < ?"
                + " ORDER BY m.start_at, m.id";
        List<Row> rows = jdbc.query(sql,
                (rs, n) -> new Row(rs.getLong("id"), rs.getLong("internship_id"), rs.getInt("seq"),
                        rs.getObject("start_at", OffsetDateTime.class), rs.getObject("end_at", OffsetDateTime.class),
                        rs.getBoolean("is_final"), rs.getString("status"), rs.getString("join_url"),
                        rs.getObject("pays_id", Long.class)),
                f.from().minusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC),
                f.to().plusDays(2).atStartOfDay().atOffset(ZoneOffset.UTC));
        OffsetDateTime now = clock.now();
        Map<Long, String> zones = new HashMap<>();
        return rows.stream().map(r -> {
            PlanningItemDto it = byInternship.get(r.internshipId());
            MeetingStatus st = MeetingStatus.valueOf(r.status());
            if ((st == MeetingStatus.PLANNED || st == MeetingStatus.POSTPONED) && r.endAt() != null && !r.endAt().isAfter(now)) {
                st = MeetingStatus.DONE;
            }
            String zone = zones.computeIfAbsent(r.paysId() == null ? -1L : r.paysId(),
                    k -> clock.zone(k < 0 ? null : k).getId());
            return new PlanningMeetingDto(r.id(), r.internshipId(), it.reference(), it.internId(), it.internName(), r.seq(),
                    r.startAt(), r.endAt(), r.isFinal(), st, r.joinUrl(), zone);
        }).toList();
    }

    // ── Tableau de bord ──────────────────────────────────────────────────────

    /**
     * Compte tous les stages du périmètre, dossiers archivés inclus (ils font l'historique des
     * « Terminés ») ; les listes « prochainement » ne montrent que les dossiers non archivés.
     */
    public DashboardDto dashboard(List<Long> requestedPays) {
        requireRead();
        int n = settings.upcomingDays();   // 1..365, validé par HrSettingService
        List<Long> paysIds = pays(requestedPays);
        Map<InternshipStatus, Long> byStatus = new EnumMap<>(InternshipStatus.class);
        for (InternshipStatus st : InternshipStatus.values()) byStatus.put(st, 0L);
        if (noCountry(paysIds)) {
            return new DashboardDto(0, byStatus, 0, 0, 0, List.of(), List.of(), List.of(), List.of(), n);
        }
        String base = base(todayPays(paysIds));
        String scope = paysIds == null ? "" : " AND s.intern_pays_id IN (" + joinIds(paysIds) + ")";

        for (KeyCount c : jdbc.query(base + "SELECT s.status AS k, COUNT(*) AS n FROM s WHERE 1 = 1" + scope + " GROUP BY s.status",
                (rs, i) -> new KeyCount(rs.getString("k"), rs.getLong("n")), new Object[0])) {
            if (c.key() != null) byStatus.merge(InternshipStatus.valueOf(c.key()), c.n(), Long::sum);
        }
        long total = byStatus.values().stream().mapToLong(Long::longValue).sum();

        List<IdCount> depts = jdbc.query(base + "SELECT s.department_id AS id, COUNT(*) AS n FROM s WHERE 1 = 1" + scope
                + " GROUP BY s.department_id", (rs, i) -> new IdCount(rs.getLong("id"), rs.getLong("n")), new Object[0]);
        List<IdCount> types = jdbc.query(base + "SELECT s.type_value_id AS id, COUNT(*) AS n FROM s WHERE 1 = 1" + scope
                + " GROUP BY s.type_value_id", (rs, i) -> new IdCount(rs.getLong("id"), rs.getLong("n")), new Object[0]);
        Map<Long, String> deptLabels = lookups.departmentLabels(depts.stream().map(IdCount::id).toList());
        Map<Long, String> typeLabels = lookups.listLabels(types.stream().map(IdCount::id).toList());

        List<PlanningItemDto> startingSoon = planningItems(base + PLANNING_COLUMNS
                + "WHERE i.archived = 0 AND s.status = 'PREPARATION' AND s.start_date BETWEEN s.today AND DATEADD(day, " + n + ", s.today)"
                + scope + " ORDER BY s.start_date, s.id", List.of());
        List<PlanningItemDto> endingSoon = planningItems(base + PLANNING_COLUMNS
                + "WHERE i.archived = 0 AND s.status = 'IN_PROGRESS' AND s.effective_end BETWEEN s.today AND DATEADD(day, " + n + ", s.today)"
                + scope + " ORDER BY s.effective_end, s.id", List.of());

        return new DashboardDto(total, byStatus, byStatus.get(InternshipStatus.IN_PROGRESS),
                byStatus.get(InternshipStatus.PREPARATION), byStatus.get(InternshipStatus.COMPLETED),
                counts(depts, deptLabels), counts(types, typeLabels), startingSoon, endingSoon, n);
    }

    // ── Documents et conventions ─────────────────────────────────────────────

    /** Tous les documents du périmètre (dossiers archivés compris, RG5), le plus récent d'abord. */
    public List<InternDocumentDto> documents(DocumentFilter f) {
        requireRead();
        List<Long> paysIds = pays(f.paysId());
        if (noCountry(paysIds)) return List.of();
        List<Object> p = new ArrayList<>();
        StringBuilder sql = new StringBuilder("""
                SELECT doc.id, doc.intern_id, doc.internship_id, doc.type_value_id, doc.file_name, doc.content_type,
                       doc.size_bytes, doc.uploaded_by, doc.uploaded_at, i.matricule, i.first_name, i.last_name, t.reference
                FROM dbo.intern_documents doc
                JOIN dbo.interns i ON i.id = doc.intern_id
                LEFT JOIN dbo.internships t ON t.id = doc.internship_id
                WHERE doc.deleted = 0""");
        if (paysIds != null) sql.append(" AND i.pays_id IN (").append(joinIds(paysIds)).append(")");
        appendIds(sql, p, "doc.type_value_id", f.typeIds());
        appendIds(sql, p, "doc.intern_id", f.internIds());
        appendIds(sql, p, "doc.internship_id", f.internshipIds());
        if (f.q() != null && !f.q().isBlank()) {
            String like = "%" + escapeLike(f.q().trim()) + "%";
            sql.append(" AND (i.last_name LIKE ? ESCAPE '\\' OR i.first_name LIKE ? ESCAPE '\\' OR i.matricule LIKE ? ESCAPE '\\'"
                     + " OR CONCAT(i.first_name, ' ', i.last_name) LIKE ? ESCAPE '\\' OR doc.file_name LIKE ? ESCAPE '\\')");
            Collections.addAll(p, like, like, like, like, like);
        }
        sql.append(" ORDER BY doc.uploaded_at DESC, doc.id DESC");
        List<DocRow> rows = jdbc.query(sql.toString(), (rs, n) -> DocRow.of(rs), p.toArray());
        Map<Long, String> types = lookups.listLabels(rows.stream().map(DocRow::typeId).collect(Collectors.toSet()));
        Map<Long, String> users = lookups.userNames(rows.stream().map(DocRow::uploadedBy).collect(Collectors.toSet()));
        return rows.stream().map(r -> new InternDocumentDto(r.id(), r.internId(), r.matricule(), fullName(r.firstName(), r.lastName()),
                r.internshipId(), r.reference(), r.typeId(), get(types, r.typeId()), r.fileName(), r.contentType(),
                r.sizeBytes(), get(users, r.uploadedBy()), r.uploadedAt())).toList();
    }

    // ── Internals ────────────────────────────────────────────────────────────

    /**
     * Base commune : chaque stage du périmètre avec son statut calculé en SQL (même règle que
     * InternshipStatusCalculator), sa fin effective et le « aujourd'hui » de son pays.
     */
    private String base(Collection<Long> paysIds) {
        return "WITH d AS (SELECT pays_id, today FROM " + clock.todayTable(paysIds) + "),\n"
             + "s AS (\n"
             + "  SELECT t.*, i.pays_id AS intern_pays_id, d.today,\n"
             + "         COALESCE(t.actual_end_date, t.end_date) AS effective_end,\n"
             + "         ROW_NUMBER() OVER (PARTITION BY t.intern_id ORDER BY t.start_date DESC, t.id DESC) AS rn,\n"
             + "         COUNT(*) OVER (PARTITION BY t.intern_id) AS internship_count,\n"
             + "         " + InternshipStatusCalculator.sqlCase("t", "d.today") + " AS status\n"
             + "  FROM dbo.internships t\n"
             + "  JOIN dbo.interns i ON i.id = t.intern_id\n"
             + "  JOIN d ON d.pays_id = i.pays_id\n"
             + ")\n";
    }

    /**
     * Pays effectivement lus : drapeaux bornés au périmètre ; null = aucun filtre (rôle « Tous les pays »).
     * Les identifiants nuls sont écartés ; une liste vide veut dire « aucun pays » (voir {@link #noCountry}).
     */
    private List<Long> pays(List<Long> requested) {
        List<Long> ids = tenantService.resolvePaysList(requested);
        return ids == null ? null : ids.stream().filter(Objects::nonNull).distinct().toList();
    }

    /** Aucun pays lisible : résultat vide, jamais de {@code IN ()} (refusé par SQL Server). */
    private static boolean noCountry(List<Long> paysIds) { return paysIds != null && paysIds.isEmpty(); }

    /** Pays pour lesquels calculer « aujourd'hui » quand il n'y a pas de filtre. */
    private Collection<Long> todayPays(List<Long> paysIds) {
        return paysIds != null ? paysIds : jdbc.queryForList("SELECT DISTINCT pays_id FROM dbo.interns", Long.class);
    }

    private static void appendCommon(StringBuilder sql, List<Object> p, List<Long> typeIds, List<Long> departmentIds,
                                     List<Long> supervisorIds, List<InternshipStatus> status, LocalDate from, LocalDate to) {
        appendIds(sql, p, "s.type_value_id", typeIds);
        appendIds(sql, p, "s.department_id", departmentIds);
        appendIds(sql, p, "s.supervisor_user_id", supervisorIds);
        List<InternshipStatus> st = status == null ? List.of() : status.stream().filter(Objects::nonNull).distinct().toList();
        if (!st.isEmpty()) {
            sql.append(" AND s.status IN (").append(st.stream().map(x -> "?").collect(Collectors.joining(", "))).append(")");
            st.forEach(x -> p.add(x.name()));
        }
        // période = chevauchement avec [start_date, fin effective]
        if (to != null)   { sql.append(" AND s.start_date <= ?");    p.add(to); }
        if (from != null) { sql.append(" AND s.effective_end >= ?"); p.add(from); }
    }

    /** Filtre à choix multiple sur un identifiant : {@code = ?} pour une valeur, {@code IN (?, ?)} au-delà, rien si vide. */
    private static void appendIds(StringBuilder sql, List<Object> p, String column, List<Long> ids) {
        List<Long> kept = ids == null ? List.of() : ids.stream().filter(Objects::nonNull).distinct().toList();
        if (kept.isEmpty()) return;
        if (kept.size() == 1) { sql.append(" AND ").append(column).append(" = ?"); p.add(kept.get(0)); return; }
        sql.append(" AND ").append(column).append(" IN (").append(kept.stream().map(x -> "?").collect(Collectors.joining(", "))).append(")");
        p.addAll(kept);
    }

    private List<PlanningItemDto> planningItems(String sql, List<Object> params) {
        List<PlanRow> rows = jdbc.query(sql, (rs, n) -> PlanRow.of(rs), params.toArray());
        Set<Long> values = new HashSet<>(), depts = new HashSet<>(), users = new HashSet<>();
        rows.forEach(r -> { values.add(r.typeId()); depts.add(r.departmentId()); users.add(r.supervisorId()); });
        Map<Long, String> v = lookups.listLabels(values), d = lookups.departmentLabels(depts), u = lookups.userNames(users);
        return rows.stream().map(r -> new PlanningItemDto(r.internshipId(), r.reference(), r.internId(), r.matricule(),
                fullName(r.firstName(), r.lastName()), get(v, r.typeId()), get(d, r.departmentId()), get(u, r.supervisorId()),
                r.startDate(), r.endDate(), r.actualEndDate(), r.effectiveEnd(), r.status(), r.archived())).toList();
    }

    private List<InternListRowDto> toListRows(List<ListRow> rows) {
        Set<Long> pays = new HashSet<>(), values = new HashSet<>(), depts = new HashSet<>(), users = new HashSet<>();
        for (ListRow r : rows) {
            pays.add(r.paysId());
            values.add(r.schoolValueId());
            values.add(r.typeId());
            depts.add(r.departmentId());
            users.add(r.supervisorId());
        }
        Map<Long, String> pn = lookups.paysNames(pays), v = lookups.listLabels(values),
                d = lookups.departmentLabels(depts), u = lookups.userNames(users);
        return rows.stream().map(r -> new InternListRowDto(r.internId(), r.matricule(), r.lastName(), r.firstName(), r.paysId(),
                get(pn, r.paysId()), r.schoolValueId() != null ? get(v, r.schoolValueId()) : r.schoolLabel(), r.archived(),
                r.internshipCount(), r.internshipId(), r.reference(), r.typeId(), get(v, r.typeId()), r.departmentId(),
                get(d, r.departmentId()), r.supervisorId(), get(u, r.supervisorId()), r.startDate(), r.endDate(),
                r.actualEndDate(), r.status())).toList();
    }

    private static List<CountDto> counts(List<IdCount> rows, Map<Long, String> labels) {
        return rows.stream().map(c -> new CountDto(c.id(), get(labels, c.id()), c.n()))
                .sorted(Comparator.comparingLong(CountDto::count).reversed()).toList();
    }

    private void requireRead() {
        if (!access.canRead()) throw new AppException(ErrorCode.FORBIDDEN, "Action non autorisée pour votre rôle");
    }

    private static void assertWindow(LocalDate from, LocalDate to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new AppException(ErrorCode.INTERNSHIP_INVALID_PERIOD, "Période invalide : « du » est après « au »");
        }
    }

    /** Only Long values — never client text. */
    private static String joinIds(Collection<Long> ids) {
        return ids.stream().filter(Objects::nonNull).map(String::valueOf).collect(Collectors.joining(","));
    }

    static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_").replace("[", "\\[");
    }

    private static String fullName(String first, String last) {
        return ((first == null ? "" : first) + " " + (last == null ? "" : last)).trim();
    }

    private static InternshipStatus statusOf(ResultSet rs) throws SQLException {
        String s = rs.getString("status");
        return s == null ? null : InternshipStatus.valueOf(s);
    }

    private record KeyCount(String key, long n) {}
    private record IdCount(Long id, long n) {}

    private record ListRow(Long internId, String matricule, String lastName, String firstName, Long paysId, boolean archived,
                           Long schoolValueId, String schoolLabel, int internshipCount, Long internshipId, String reference,
                           Long typeId, Long departmentId, Long supervisorId, LocalDate startDate, LocalDate endDate,
                           LocalDate actualEndDate, InternshipStatus status) {
        static ListRow of(ResultSet rs) throws SQLException {
            return new ListRow(rs.getLong("intern_id"), rs.getString("matricule"), rs.getString("last_name"),
                    rs.getString("first_name"), rs.getObject("pays_id", Long.class), rs.getBoolean("archived"),
                    rs.getObject("school_value_id", Long.class), rs.getString("school_label"), rs.getInt("internship_count"),
                    rs.getObject("internship_id", Long.class), rs.getString("reference"),
                    rs.getObject("type_value_id", Long.class), rs.getObject("department_id", Long.class),
                    rs.getObject("supervisor_user_id", Long.class), rs.getObject("start_date", LocalDate.class),
                    rs.getObject("end_date", LocalDate.class), rs.getObject("actual_end_date", LocalDate.class), statusOf(rs));
        }
    }

    private record PlanRow(Long internshipId, String reference, Long internId, String matricule, String firstName,
                           String lastName, Long typeId, Long departmentId, Long supervisorId, LocalDate startDate,
                           LocalDate endDate, LocalDate actualEndDate, LocalDate effectiveEnd, InternshipStatus status,
                           boolean archived) {
        static PlanRow of(ResultSet rs) throws SQLException {
            return new PlanRow(rs.getLong("internship_id"), rs.getString("reference"), rs.getLong("intern_id"),
                    rs.getString("matricule"), rs.getString("first_name"), rs.getString("last_name"),
                    rs.getObject("type_value_id", Long.class), rs.getObject("department_id", Long.class),
                    rs.getObject("supervisor_user_id", Long.class), rs.getObject("start_date", LocalDate.class),
                    rs.getObject("end_date", LocalDate.class), rs.getObject("actual_end_date", LocalDate.class),
                    rs.getObject("effective_end", LocalDate.class), statusOf(rs), rs.getBoolean("archived"));
        }
    }

    private record DocRow(Long id, Long internId, Long internshipId, Long typeId, String fileName, String contentType,
                          long sizeBytes, Long uploadedBy, OffsetDateTime uploadedAt, String matricule, String firstName,
                          String lastName, String reference) {
        static DocRow of(ResultSet rs) throws SQLException {
            return new DocRow(rs.getLong("id"), rs.getLong("intern_id"), rs.getObject("internship_id", Long.class),
                    rs.getObject("type_value_id", Long.class), rs.getString("file_name"), rs.getString("content_type"),
                    rs.getLong("size_bytes"), rs.getObject("uploaded_by", Long.class),
                    rs.getObject("uploaded_at", OffsetDateTime.class), rs.getString("matricule"), rs.getString("first_name"),
                    rs.getString("last_name"), rs.getString("reference"));
        }
    }

    /** Null-safe label lookup (an absent id has no label; immutable maps refuse a null key). */
    private static <V> V get(Map<Long, V> map, Long id) { return id == null || map == null ? null : map.get(id); }
}
