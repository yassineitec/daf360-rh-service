package com.daf360.rh.internship;

import com.daf360.rh.domain.enums.InternshipStatus;
import com.daf360.rh.dto.internship.*;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.security.TenantService;
import com.daf360.rh.service.HrSettingService;
import com.daf360.rh.service.InternshipQueryService;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class InternshipQueryServiceTest {
    static final long TN = 179L, EG = 53L;

    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    TenantService tenantService = mock(TenantService.class);
    InternshipClock clock = mock(InternshipClock.class);
    InternAccess access = new InternAccess(tenantService);
    HrSettingService settings = mock(HrSettingService.class);
    InternLookups lookups = mock(InternLookups.class);
    InternshipQueryService service = new InternshipQueryService(jdbc, tenantService, clock, access, settings, lookups);

    @BeforeEach void setUp() {
        as("RH_VIEW_INTERNS");
        when(tenantService.resolvePaysList(any())).thenReturn(List.of(TN));
        when(clock.todayTable(any())).thenAnswer(inv -> "(VALUES " + inv.getArgument(0) + ") AS d(pays_id, today)");
        when(settings.upcomingDays()).thenReturn(20);
    }

    @AfterEach void tearDown() { SecurityContextHolder.clearContext(); }

    static void as(String... a) { SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("x", null, a)); }

    static InternFilter filter() { return new InternFilter(null, null, null, null, null, null, null, false, null); }

    record Call(String sql, List<Object> params) {}

    /** Every jdbc.query(sql, RowMapper, params...) call, in order. */
    @SuppressWarnings("unchecked")
    List<Call> queries() {
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> params = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc, atLeastOnce()).query(sql.capture(), any(RowMapper.class), params.capture());
        List<Call> out = new ArrayList<>();
        for (int i = 0; i < sql.getAllValues().size(); i++) {
            Object p = i < params.getAllValues().size() ? params.getAllValues().get(i) : null;
            out.add(new Call(sql.getAllValues().get(i), p instanceof Object[] arr ? Arrays.asList(arr) : p == null ? List.of() : List.of(p)));
        }
        return out;
    }

    static void fails(ThrowingCallable call, ErrorCode code, String fragment) {
        assertThatThrownBy(call).isInstanceOf(AppException.class).hasMessageContaining(fragment)
                .extracting("errorCode").isEqualTo(code);
    }

    // ── 1 liste sans filtre ──
    @Test void list_latestInternshipPerIntern_withStatusInSql() {
        service.list(filter());
        String sql = queries().get(0).sql();
        assertThat(sql).contains("ROW_NUMBER() OVER (PARTITION BY t.intern_id ORDER BY t.start_date DESC, t.id DESC)")
                .contains("s.rn = 1")
                .contains("i.archived = 0")
                .contains("i.pays_id IN (179)")
                .contains(InternshipStatusCalculator.sqlCase("t", "d.today"));
        verify(clock).todayTable(List.of(TN));
    }

    // ── 2 recherche ──
    @Test void list_search_isEscaped() {
        service.list(new InternFilter("ben_a%", null, null, null, null, null, null, false, null));
        Call c = queries().get(0);
        assertThat(c.params()).containsExactly("%ben\\_a\\%%", "%ben\\_a\\%%", "%ben\\_a\\%%", "%ben\\_a\\%%");
        assertThat(c.sql()).contains("i.last_name LIKE ? ESCAPE '\\'").contains("i.first_name LIKE ? ESCAPE '\\'")
                .contains("i.matricule LIKE ? ESCAPE '\\'").contains("CONCAT(i.first_name, ' ', i.last_name) LIKE ? ESCAPE '\\'");
    }

    // ── 3 statuts et période ──
    @Test void list_statusAndPeriod() {
        LocalDate from = LocalDate.of(2026, 7, 1), to = LocalDate.of(2026, 7, 31);
        service.list(new InternFilter(null, List.of(3L), List.of(4L), List.of(20L), List.of(InternshipStatus.IN_PROGRESS, InternshipStatus.SUSPENDED),
                from, to, false, null));
        Call c = queries().get(0);
        assertThat(c.sql()).contains("s.type_value_id = ?").contains("s.department_id = ?").contains("s.supervisor_user_id = ?")
                .contains("s.status IN (?, ?)").contains("s.start_date <= ?").contains("s.effective_end >= ?");
        assertThat(c.params()).containsExactly(3L, 4L, 20L, "IN_PROGRESS", "SUSPENDED", to, from);
    }

    // ── 4 archivés ──
    @Test void list_withArchived_hasNoArchivedClause() {
        service.list(new InternFilter(null, null, null, null, null, null, null, true, null));
        assertThat(queries().get(0).sql()).doesNotContain("archived = 0");
    }

    // ── 5 pays demandé hors périmètre ──
    @Test void list_requestedCountryIsBoundedToTheScope() {
        when(tenantService.resolvePaysList(List.of(EG))).thenReturn(List.of(TN));
        service.list(new InternFilter(null, null, null, null, null, null, null, false, List.of(EG)));
        assertThat(queries().get(0).sql()).contains("i.pays_id IN (179)").doesNotContain("53");
    }

    // ── 6 périmètre non filtré ──
    @Test void list_unfilteredScope_noCountryClause_todayForEveryInternCountry() {
        when(tenantService.resolvePaysList(any())).thenReturn(null);
        when(jdbc.queryForList("SELECT DISTINCT pays_id FROM dbo.interns", Long.class)).thenReturn(List.of(TN, EG));
        service.list(filter());
        assertThat(queries().get(0).sql()).doesNotContain("i.pays_id IN");
        verify(clock).todayTable(List.of(TN, EG));
    }

    // ── 7 période invalide ──
    @Test void list_fromAfterTo_isInvalid() {
        fails(() -> service.list(new InternFilter(null, null, null, null, null, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 7, 1), false, null)),
                ErrorCode.INTERNSHIP_INVALID_PERIOD, "Période invalide");
    }

    // ── list row mapping ──
    @Test @SuppressWarnings("unchecked")
    void list_resolvesLabelsInBatches() throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("intern_id")).thenReturn(5L);
        when(rs.getString("matricule")).thenReturn("STG-2026-0001");
        when(rs.getString("last_name")).thenReturn("Ben Ali");
        when(rs.getString("first_name")).thenReturn("Sami");
        when(rs.getObject("pays_id", Long.class)).thenReturn(TN);
        when(rs.getBoolean("archived")).thenReturn(false);
        when(rs.getObject("school_value_id", Long.class)).thenReturn(null);
        when(rs.getString("school_label")).thenReturn("ENIT");
        when(rs.getInt("internship_count")).thenReturn(2);
        when(rs.getObject("internship_id", Long.class)).thenReturn(50L);
        when(rs.getString("reference")).thenReturn("ST-2026-0002");
        when(rs.getObject("type_value_id", Long.class)).thenReturn(30L);
        when(rs.getObject("department_id", Long.class)).thenReturn(4L);
        when(rs.getObject("supervisor_user_id", Long.class)).thenReturn(20L);
        when(rs.getObject("start_date", LocalDate.class)).thenReturn(LocalDate.of(2026, 7, 1));
        when(rs.getObject("end_date", LocalDate.class)).thenReturn(LocalDate.of(2026, 8, 31));
        when(rs.getString("status")).thenReturn("IN_PROGRESS");
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(inv -> List.of(((RowMapper<Object>) inv.getArgument(1)).mapRow(rs, 0)));
        when(lookups.paysNames(any())).thenReturn(Map.of(TN, "Tunisie"));
        when(lookups.listLabels(any())).thenReturn(Map.of(30L, "PFE"));
        when(lookups.departmentLabels(any())).thenReturn(Map.of(4L, "IT"));
        when(lookups.userNames(any())).thenReturn(Map.of(20L, "Ali Encadrant"));

        List<InternListRowDto> rows = service.list(filter());
        assertThat(rows).hasSize(1);
        InternListRowDto r = rows.get(0);
        assertThat(r.schoolName()).isEqualTo("ENIT");
        assertThat(r.paysName()).isEqualTo("Tunisie");
        assertThat(r.typeLabel()).isEqualTo("PFE");
        assertThat(r.departmentLabel()).isEqualTo("IT");
        assertThat(r.supervisorName()).isEqualTo("Ali Encadrant");
        assertThat(r.status()).isEqualTo(InternshipStatus.IN_PROGRESS);
        assertThat(r.internshipCount()).isEqualTo(2);
    }

    // ── 8 planning ──
    @Test void planning_window_andArchivedExcludedByDefault() {
        LocalDate from = LocalDate.of(2026, 7, 1), to = LocalDate.of(2026, 7, 31);
        service.planning(new PlanningFilter(from, to, null, null, null, null, false, null));
        Call c = queries().get(0);
        assertThat(c.sql()).doesNotContain("s.rn = 1").contains("i.archived = 0")
                .contains("s.start_date <= ?").contains("s.effective_end >= ?");
        assertThat(c.params()).containsExactly(to, from);
    }

    @Test void planning_withoutWindow_hasNoDateClause() {
        service.planning(new PlanningFilter(null, null, null, null, null, null, true, null));
        Call c = queries().get(0);
        assertThat(c.sql()).doesNotContain("s.start_date <= ?").doesNotContain("s.effective_end >= ?").doesNotContain("archived = 0");
    }

    // ── 9 tableau de bord ──
    @Test @SuppressWarnings("unchecked")
    void dashboard_countsAndHorizon() throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("k")).thenReturn("IN_PROGRESS", "PREPARATION");
        when(rs.getLong("n")).thenReturn(3L, 2L);
        when(jdbc.query(contains("GROUP BY s.status"), any(RowMapper.class), any(Object[].class))).thenAnswer(inv -> {
            RowMapper<Object> m = inv.getArgument(1);
            return List.of(m.mapRow(rs, 0), m.mapRow(rs, 1));
        });
        DashboardDto d = service.dashboard(null);
        assertThat(d.byStatus()).containsOnlyKeys(InternshipStatus.values());
        assertThat(d.byStatus().get(InternshipStatus.IN_PROGRESS)).isEqualTo(3L);
        assertThat(d.byStatus().get(InternshipStatus.CANCELLED)).isEqualTo(0L);
        assertThat(d.total()).isEqualTo(5L);
        assertThat(d.inProgress()).isEqualTo(3L);
        assertThat(d.upcoming()).isEqualTo(2L);
        assertThat(d.completed()).isEqualTo(0L);
        assertThat(d.upcomingDays()).isEqualTo(20);
        List<Call> calls = queries();
        assertThat(calls).anySatisfy(c -> assertThat(c.sql()).contains("s.status = 'PREPARATION'")
                .contains("s.start_date BETWEEN s.today AND DATEADD(day, 20, s.today)").contains("i.archived = 0"));
        assertThat(calls).anySatisfy(c -> assertThat(c.sql()).contains("s.status = 'IN_PROGRESS'")
                .contains("s.effective_end BETWEEN s.today AND DATEADD(day, 20, s.today)"));
        assertThat(calls).allSatisfy(c -> assertThat(c.sql()).contains("s.intern_pays_id IN (179)"));
        // counts include archived dossiers
        assertThat(calls).filteredOn(c -> c.sql().contains("GROUP BY")).allSatisfy(c -> assertThat(c.sql()).doesNotContain("archived"));
    }

    // ── documents ──
    @Test void documents_filters() {
        service.documents(new DocumentFilter(List.of(40L), List.of(5L), List.of(50L), "cv", null));
        Call c = queries().get(0);
        assertThat(c.sql()).contains("doc.deleted = 0").contains("i.pays_id IN (179)").contains("doc.type_value_id = ?")
                .contains("doc.intern_id = ?").contains("doc.internship_id = ?").contains("doc.file_name LIKE ? ESCAPE '\\'")
                .contains("ORDER BY doc.uploaded_at DESC");
        assertThat(c.params()).startsWith(40L, 5L, 50L).contains("%cv%");
    }

    // ── filtres à choix multiple : IN (?, ?) au-delà d'une valeur ──
    @Test void list_multiValueFilters() {
        service.list(new InternFilter(null, List.of(3L, 7L), List.of(4L), List.of(20L, 21L, 20L), null, null, null, false, null));
        Call c = queries().get(0);
        assertThat(c.sql()).contains("s.type_value_id IN (?, ?)").contains("s.department_id = ?")
                .contains("s.supervisor_user_id IN (?, ?)");
        assertThat(c.params()).containsExactly(3L, 7L, 4L, 20L, 21L);
    }

    @Test void documents_multiValueFilters() {
        service.documents(new DocumentFilter(List.of(40L, 41L), List.of(5L, 6L), List.of(), null, null));
        Call c = queries().get(0);
        assertThat(c.sql()).contains("doc.type_value_id IN (?, ?)").contains("doc.intern_id IN (?, ?)")
                // La colonne reste dans le SELECT : seule la clause de filtre doit disparaître.
                .doesNotContain("doc.internship_id = ?").doesNotContain("doc.internship_id IN");
        assertThat(c.params()).startsWith(40L, 41L, 5L, 6L);
    }

    // ── 10 droits ──
    @Test void everything_withoutAnyReadCode_isForbidden() {
        as("RH_VIEW_MISSIONS");
        fails(() -> service.list(filter()), ErrorCode.FORBIDDEN, "non autorisée");
        fails(() -> service.planning(new PlanningFilter(null, null, null, null, null, null, false, null)), ErrorCode.FORBIDDEN, "non autorisée");
        fails(() -> service.dashboard(null), ErrorCode.FORBIDDEN, "non autorisée");
        fails(() -> service.documents(new DocumentFilter(null, null, null, null, null)), ErrorCode.FORBIDDEN, "non autorisée");
        verifyNoInteractions(jdbc);
    }

    @Test void noReadableCountry_returnsNothing_withoutEmptyIn() {
        when(tenantService.resolvePaysList(any())).thenReturn(List.of());
        assertThat(service.list(filter())).isEmpty();
        assertThat(service.planning(new PlanningFilter(null, null, null, null, null, null, false, null))).isEmpty();
        assertThat(service.documents(new DocumentFilter(null, null, null, null, null))).isEmpty();
        DashboardDto d = service.dashboard(null);
        assertThat(d.total()).isZero();
        assertThat(d.byStatus()).containsOnlyKeys(InternshipStatus.values());
        assertThat(d.upcomingDays()).isEqualTo(20);
        verifyNoInteractions(jdbc);
    }

    // ── 11 page Profils (V1.1) ──
    @Test void activeProfiles_onlyInProgress_notArchived_inScope() {
        service.activeProfiles(null, null, null);
        Call c = queries().get(0);
        assertThat(c.sql()).contains("s.status = 'IN_PROGRESS'").contains("i.archived = 0").contains("i.pays_id IN (179)")
                .contains("ORDER BY i.last_name, i.first_name, i.id").doesNotContain("dep.label_fr = ?");
        assertThat(c.params()).isEmpty();
    }

    @Test void activeProfiles_searchAndDepartment_areParameters() {
        service.activeProfiles(" ben_a% ", " BIM & CAD ", List.of(TN));
        Call c = queries().get(0);
        assertThat(c.sql()).contains("i.matricule LIKE ? ESCAPE").contains("dep.label_fr = ?");
        assertThat(c.params()).containsExactly("%ben\\_a\\%%", "%ben\\_a\\%%", "%ben\\_a\\%%", "%ben\\_a\\%%", "BIM & CAD");
    }

    @Test void activeProfiles_mapsRowsWithLabels() throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("intern_id")).thenReturn(5L);
        when(rs.getString("matricule")).thenReturn("STG-TN-2026-001");
        when(rs.getString("first_name")).thenReturn("Sami");
        when(rs.getString("last_name")).thenReturn("Ben Ali");
        when(rs.getObject("pays_id", Long.class)).thenReturn(TN);
        when(rs.getLong("internship_id")).thenReturn(50L);
        when(rs.getString("reference")).thenReturn("ST-TN-2026-001");
        when(rs.getObject("department_id", Long.class)).thenReturn(4L);
        when(rs.getObject("supervisor_user_id", Long.class)).thenReturn(20L);
        when(rs.getObject("start_date", LocalDate.class)).thenReturn(LocalDate.of(2026, 12, 1));
        when(rs.getObject("end_date", LocalDate.class)).thenReturn(LocalDate.of(2027, 3, 31));
        when(rs.getObject("effective_end", LocalDate.class)).thenReturn(LocalDate.of(2027, 3, 31));
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(inv -> {
            RowMapper<?> m = inv.getArgument(1);
            return List.of(m.mapRow(rs, 0));
        });
        when(lookups.departmentLabels(any())).thenReturn(Map.of(4L, "BIM & CAD"));
        when(lookups.userNames(any())).thenReturn(Map.of(20L, "Ali Encadrant"));
        when(lookups.paysNames(any())).thenReturn(Map.of(TN, "Tunisie"));
        List<InternProfileRowDto> out = service.activeProfiles(null, null, null);
        assertThat(out).containsExactly(new InternProfileRowDto(5L, "STG-TN-2026-001", "Sami", "Ben Ali", TN, "Tunisie",
                "BIM & CAD", "Ali Encadrant", 50L, "ST-TN-2026-001", LocalDate.of(2026, 12, 1), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 3, 31)));
    }

    @Test void activeProfiles_withoutReadCode_isForbidden_noCountry_isEmpty() {
        as("RH_VIEW_MISSIONS");
        fails(() -> service.activeProfiles(null, null, null), ErrorCode.FORBIDDEN, "non autorisée");
        as("RH_MANAGE_INTERN_MEETINGS");
        when(tenantService.resolvePaysList(any())).thenReturn(List.of());
        assertThat(service.activeProfiles(null, null, null)).isEmpty();
        verifyNoInteractions(jdbc);
    }
}
