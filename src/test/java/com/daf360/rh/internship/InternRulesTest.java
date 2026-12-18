package com.daf360.rh.internship;

import com.daf360.rh.domain.HrDepartment;
import com.daf360.rh.domain.Intern;
import com.daf360.rh.domain.Internship;
import com.daf360.rh.dto.internship.InternIdentityRequest;
import com.daf360.rh.dto.internship.InternshipRequest;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.lists.ConfigurableListType;
import com.daf360.rh.lists.ConfigurableListTypeRepository;
import com.daf360.rh.lists.ConfigurableListValue;
import com.daf360.rh.lists.ConfigurableListValueRepository;
import com.daf360.rh.repository.HrDepartmentRepository;
import com.daf360.rh.security.PaysScopeContext;
import com.daf360.rh.security.TenantService;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class InternRulesTest {
    static final long TN = 179L, EG = 53L;
    static final long SCHOOL_T = 1L, LEVEL_T = 2L, TYPE_T = 3L;

    ConfigurableListTypeRepository listTypeRepo = mock(ConfigurableListTypeRepository.class);
    ConfigurableListValueRepository listValueRepo = mock(ConfigurableListValueRepository.class);
    HrDepartmentRepository departmentRepo = mock(HrDepartmentRepository.class);
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    TenantService tenantService = mock(TenantService.class);
    InternshipCurrency currency = mock(InternshipCurrency.class);
    InternshipClock clock = mock(InternshipClock.class);
    InternRules rules = new InternRules(listTypeRepo, listValueRepo, departmentRepo, jdbc, tenantService, currency, clock);

    @BeforeEach void setUp() {
        type("SCHOOL", SCHOOL_T);
        type("STUDY_LEVEL", LEVEL_T);
        type("INTERNSHIP_TYPE", TYPE_T);
        value(10L, SCHOOL_T, true);
        value(20L, LEVEL_T, true);
        value(30L, TYPE_T, true);
        value(31L, TYPE_T, false);
        dept(5L, TN, true);
        dept(6L, EG, true);
        dept(7L, TN, false);
        when(tenantService.getPaysScope()).thenReturn(new PaysScopeContext.Scope(false, Set.of(TN)));
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq(20L), eq(TN))).thenReturn(1);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq(20L), eq(999L))).thenReturn(1);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq(21L), eq(TN))).thenReturn(1);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq(99L), eq(TN))).thenReturn(0);
        when(clock.today(any())).thenReturn(LocalDate.now());
        when(currency.of(TN)).thenReturn("TND");
    }

    void type(String code, long id) {
        when(listTypeRepo.findByCode(code)).thenReturn(Optional.of(ConfigurableListType.builder().id(id).code(code).build()));
    }
    void value(long id, long typeId, boolean active) {
        when(listValueRepo.findById(id)).thenReturn(Optional.of(
                ConfigurableListValue.builder().id(id).listTypeId(typeId).isActive(active).build()));
    }
    void dept(long id, long pays, boolean active) {
        when(departmentRepo.findById(id)).thenReturn(Optional.of(HrDepartment.builder().id(id).paysId(pays).isActive(active).build()));
    }

    static InternIdentityRequest identity() {
        return new InternIdentityRequest(null, " Ben Ali ", "Sami", "+216 20 000 000", "sami@mail.tn", null,
                LocalDate.of(2003, 5, 1), null, 10L, null, "Informatique", 20L, "2026-2027");
    }
    static InternIdentityRequest withEmail(String email) {
        InternIdentityRequest r = identity();
        return new InternIdentityRequest(null, r.lastName(), r.firstName(), r.phone(), email, null, r.birthDate(), null,
                r.schoolValueId(), null, r.specialty(), r.studyLevelId(), r.academicYear());
    }
    static InternIdentityRequest withSchool(Long valueId, String label) {
        InternIdentityRequest r = identity();
        return new InternIdentityRequest(null, r.lastName(), r.firstName(), r.phone(), r.email(), null, r.birthDate(), null,
                valueId, label, r.specialty(), r.studyLevelId(), r.academicYear());
    }
    static InternIdentityRequest withYear(String year) {
        InternIdentityRequest r = identity();
        return new InternIdentityRequest(null, r.lastName(), r.firstName(), r.phone(), r.email(), null, r.birthDate(), null,
                r.schoolValueId(), null, r.specialty(), r.studyLevelId(), year);
    }
    static InternshipRequest stage() {
        return new InternshipRequest(30L, "Refonte du portail", 5L, 20L,
                LocalDate.of(2026, 7, 1), LocalDate.of(2026, 8, 31), null, null);
    }
    static InternshipRequest stage(Long type, Long dept, Long sup, LocalDate start, LocalDate end, BigDecimal amount) {
        return new InternshipRequest(type, "Refonte du portail", dept, sup, start, end, amount, null);
    }

    static void fails(ThrowingCallable call, ErrorCode code, String fragment) {
        assertThatThrownBy(call).isInstanceOf(AppException.class)
                .hasMessageContaining(fragment)
                .extracting("errorCode").isEqualTo(code);
    }

    // ── 1–5 identité ──
    @Test void identity_valid_isAppliedTrimmed() {
        Intern i = new Intern();
        rules.applyIdentity(i, identity());
        assertThat(i.getLastName()).isEqualTo("Ben Ali");
        assertThat(i.getSchoolValueId()).isEqualTo(10L);
        assertThat(i.getStudyLevelValueId()).isEqualTo(20L);
        assertThat(i.getAcademicYear()).isEqualTo("2026-2027");
    }

    @Test void identity_requiredFields() {
        InternIdentityRequest r = identity();
        fails(() -> rules.applyIdentity(new Intern(), new InternIdentityRequest(null, " ", r.firstName(), r.phone(), r.email(), null,
                null, null, 10L, null, r.specialty(), 20L, r.academicYear())), ErrorCode.INTERN_INVALID, "Nom obligatoire");
        fails(() -> rules.applyIdentity(new Intern(), new InternIdentityRequest(null, r.lastName(), null, r.phone(), r.email(), null,
                null, null, 10L, null, r.specialty(), 20L, r.academicYear())), ErrorCode.INTERN_INVALID, "Prénom obligatoire");
        fails(() -> rules.applyIdentity(new Intern(), new InternIdentityRequest(null, r.lastName(), r.firstName(), null, r.email(), null,
                null, null, 10L, null, r.specialty(), 20L, r.academicYear())), ErrorCode.INTERN_INVALID, "Téléphone obligatoire");
        fails(() -> rules.applyIdentity(new Intern(), withEmail(null)), ErrorCode.INTERN_INVALID, "Email obligatoire");
        fails(() -> rules.applyIdentity(new Intern(), new InternIdentityRequest(null, r.lastName(), r.firstName(), r.phone(), r.email(), null,
                null, null, 10L, null, "", 20L, r.academicYear())), ErrorCode.INTERN_INVALID, "Spécialité obligatoire");
        fails(() -> rules.applyIdentity(new Intern(), new InternIdentityRequest(null, r.lastName(), r.firstName(), r.phone(), r.email(), null,
                null, null, 10L, null, r.specialty(), null, r.academicYear())), ErrorCode.INTERN_INVALID, "Niveau d'études obligatoire");
        fails(() -> rules.applyIdentity(new Intern(), withYear(null)), ErrorCode.INTERN_INVALID, "Année universitaire");
        fails(() -> rules.applyIdentity(new Intern(), null), ErrorCode.INTERN_INVALID, "obligatoires");
    }

    @Test void identity_invalidEmail() {
        fails(() -> rules.applyIdentity(new Intern(), withEmail("abc@")), ErrorCode.INTERN_INVALID, "Email invalide");
    }

    @Test void identity_school_required() {
        fails(() -> rules.applyIdentity(new Intern(), withSchool(null, "  ")), ErrorCode.INTERN_INVALID, "Établissement obligatoire");
    }

    @Test void identity_school_fromAnotherList_isUnknown() {
        fails(() -> rules.applyIdentity(new Intern(), withSchool(20L, null)), ErrorCode.INTERN_INVALID, "Établissement inconnu");
    }

    @Test void identity_schoolValue_clearsTheFreeLabel() {
        Intern i = Intern.builder().schoolLabel("ENIT").build();
        rules.applyIdentity(i, withSchool(10L, "ignored"));
        assertThat(i.getSchoolValueId()).isEqualTo(10L);
        assertThat(i.getSchoolLabel()).isNull();
    }

    @Test void identity_freeLabel_clearsTheValue() {
        Intern i = Intern.builder().schoolValueId(10L).build();
        rules.applyIdentity(i, withSchool(null, "  École libre  "));
        assertThat(i.getSchoolValueId()).isNull();
        assertThat(i.getSchoolLabel()).isEqualTo("École libre");
    }

    @Test void identity_academicYear_format() {
        String msg = "Année universitaire au format AAAA-AAAA (ex. 2026-2027)";
        fails(() -> rules.applyIdentity(new Intern(), withYear("2026-2028")), ErrorCode.INTERN_INVALID, msg);
        fails(() -> rules.applyIdentity(new Intern(), withYear("26-27")), ErrorCode.INTERN_INVALID, msg);
    }

    @Test void identity_futureBirthDate() {
        InternIdentityRequest r = identity();
        fails(() -> rules.applyIdentity(new Intern(), new InternIdentityRequest(null, r.lastName(), r.firstName(), r.phone(), r.email(), null,
                LocalDate.now().plusDays(1), null, 10L, null, r.specialty(), 20L, r.academicYear())),
                ErrorCode.INTERN_INVALID, "Date de naissance invalide");
    }

    @Test void identity_changes_areListed() {
        Intern i = new Intern();
        rules.applyIdentity(i, identity());
        List<String> changes = rules.applyIdentity(i, withEmail("autre@mail.tn"));
        assertThat(changes).containsExactly("Email : sami@mail.tn → autre@mail.tn");
        assertThat(rules.applyIdentity(i, withEmail("autre@mail.tn"))).isEmpty();
    }

    // ── 6 période ──
    @Test void period_endEqualsStart_isRefused() {
        LocalDate d = LocalDate.of(2026, 7, 1);
        fails(() -> rules.applyInternship(new Internship(), stage(30L, 5L, 20L, d, d, null), TN),
                ErrorCode.INTERNSHIP_INVALID_PERIOD, "La date de fin doit être postérieure à la date de début");
    }

    @Test void period_missing_isRefused() {
        fails(() -> rules.applyInternship(new Internship(), stage(30L, 5L, 20L, null, LocalDate.of(2026, 8, 1), null), TN),
                ErrorCode.INTERNSHIP_INVALID_PERIOD, "La période du stage est obligatoire");
        fails(() -> rules.applyInternship(new Internship(), stage(30L, 5L, 20L, LocalDate.of(2026, 8, 1), null, null), TN),
                ErrorCode.INTERNSHIP_INVALID_PERIOD, "La période du stage est obligatoire");
    }

    // ── 7 département ──
    @Test void department_otherCountryOrInactive_isUnknown() {
        LocalDate s = LocalDate.of(2026, 7, 1), e = LocalDate.of(2026, 8, 1);
        fails(() -> rules.applyInternship(new Internship(), stage(30L, 6L, 20L, s, e, null), TN), ErrorCode.INTERN_INVALID, "Département inconnu pour ce pays");
        fails(() -> rules.applyInternship(new Internship(), stage(30L, 7L, 20L, s, e, null), TN), ErrorCode.INTERN_INVALID, "Département inconnu pour ce pays");
    }

    // ── 8 encadrant ──
    @Test void supervisor_inactiveOrOutOfScope_isRefused() {
        LocalDate s = LocalDate.of(2026, 7, 1), e = LocalDate.of(2026, 8, 1);
        fails(() -> rules.applyInternship(new Internship(), stage(30L, 5L, 99L, s, e, null), TN),
                ErrorCode.INTERN_SUPERVISOR_INVALID, "collaborateur actif");
    }

    @Test void supervisor_unchanged_isAcceptedWithoutQuery() {
        Internship existing = existing();
        existing.setSupervisorUserId(99L);   // devenu inactif depuis
        rules.applyInternship(existing, stage(30L, 5L, 99L, existing.getStartDate(), existing.getEndDate(), null), TN);
        verify(jdbc, never()).queryForObject(anyString(), eq(Integer.class), eq(99L), any());
    }

    @Test void supervisor_query_isScopedToTheCallerCountries() {
        rules.applyInternship(new Internship(), stage(), TN);
        verify(jdbc).queryForObject(argThat((String sql) -> sql.contains("u.isActive = 1") && sql.contains("u.is_employee = 1")
                && sql.contains("u.pays_id = ?") && sql.contains("u.pays_id IN (179)")), eq(Integer.class), eq(20L), eq(TN));
    }

    @Test void supervisor_fromAnotherCountry_isRefused() {
        // 30 = active employee of EG (in the caller's scope, but not the intern's country)
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq(30L), eq(TN))).thenReturn(0);
        LocalDate s = LocalDate.of(2026, 7, 1), e = LocalDate.of(2026, 8, 1);
        fails(() -> rules.applyInternship(new Internship(), stage(30L, 5L, 30L, s, e, null), TN),
                ErrorCode.INTERN_SUPERVISOR_INVALID, "du pays du stagiaire");
    }

    @Test void birthDate_isCheckedAgainstTheCountryToday() {
        when(clock.today(TN)).thenReturn(LocalDate.of(2003, 5, 1));
        fails(() -> rules.applyIdentity(Intern.builder().paysId(TN).build(), identity()), ErrorCode.INTERN_INVALID, "Date de naissance invalide");
        when(clock.today(TN)).thenReturn(LocalDate.of(2003, 5, 2));
        assertThatCode(() -> rules.applyIdentity(Intern.builder().paysId(TN).build(), identity())).doesNotThrowAnyException();
    }

    // ── 9 type désactivé ──
    @Test void inactiveType_refusedOnCreate_acceptedWhenUnchanged() {
        LocalDate s = LocalDate.of(2026, 7, 1), e = LocalDate.of(2026, 8, 1);
        fails(() -> rules.applyInternship(new Internship(), stage(31L, 5L, 20L, s, e, null), TN), ErrorCode.INTERN_INVALID, "Type de stage désactivé");
        Internship existing = existing();
        existing.setTypeValueId(31L);
        assertThatCode(() -> rules.applyInternship(existing, stage(31L, 5L, 20L, existing.getStartDate(), existing.getEndDate(), null), TN))
                .doesNotThrowAnyException();
    }

    // ── 10 gratification ──
    @Test void stipend_negative_isRefused() {
        LocalDate s = LocalDate.of(2026, 7, 1), e = LocalDate.of(2026, 8, 1);
        fails(() -> rules.applyInternship(new Internship(), stage(30L, 5L, 20L, s, e, new BigDecimal("-1")), TN),
                ErrorCode.INTERN_INVALID, "négative");
    }

    @Test void stipend_withoutCurrency_isRefused() {
        when(departmentRepo.findById(8L)).thenReturn(Optional.of(HrDepartment.builder().id(8L).paysId(999L).isActive(true).build()));
        LocalDate s = LocalDate.of(2026, 7, 1), e = LocalDate.of(2026, 8, 1);
        fails(() -> rules.applyInternship(new Internship(), stage(30L, 8L, 20L, s, e, new BigDecimal("300")), 999L),
                ErrorCode.INTERNSHIP_CURRENCY_MISSING, "DEVISE");
    }

    @Test void stipend_takesTheCountryCurrency_andNullAmountMeansNoCurrency() {
        LocalDate s = LocalDate.of(2026, 7, 1), e = LocalDate.of(2026, 8, 1);
        Internship t = new Internship();
        rules.applyInternship(t, stage(30L, 5L, 20L, s, e, new BigDecimal("450.5")), TN);
        assertThat(t.getStipendAmount()).isEqualByComparingTo("450.500");
        assertThat(t.getStipendAmount().scale()).isEqualTo(3);
        assertThat(t.getStipendCurrency()).isEqualTo("TND");
        Internship u = new Internship();
        rules.applyInternship(u, stage(30L, 5L, 20L, s, e, null), TN);
        assertThat(u.getStipendAmount()).isNull();
        assertThat(u.getStipendCurrency()).isNull();
    }

    // ── 11 changements lisibles ──
    @Test void existingInternship_returnsReadableChanges() {
        Internship existing = existing();
        existing.setSubject("A");
        InternshipRequest r = new InternshipRequest(30L, "B", 5L, 21L, existing.getStartDate(), existing.getEndDate(), null, null);
        List<String> changes = rules.applyInternship(existing, r, TN);
        assertThat(changes).contains("Sujet : A → B", "Encadrant : #20 → #21");
        assertThat(existing.getSupervisorUserId()).isEqualTo(21L);
    }

    @Test void newInternship_returnsNoChanges() {
        assertThat(rules.applyInternship(new Internship(), stage(), TN)).isEmpty();
    }

    @Test void actualEnd_beforeNewStart_isRefused() {
        Internship existing = existing();
        existing.setActualEndDate(LocalDate.of(2026, 7, 10));
        fails(() -> rules.applyInternship(existing, stage(30L, 5L, 20L, LocalDate.of(2026, 7, 15), LocalDate.of(2026, 9, 1), null), TN),
                ErrorCode.INTERNSHIP_INVALID_PERIOD, "effacez-la");
    }

    @Test void appraisalAndReason_limits() {
        assertThat(InternRules.appraisal("  bien  ")).isEqualTo("bien");
        assertThat(InternRules.appraisal("   ")).isNull();
        fails(() -> InternRules.appraisal("x".repeat(4001)), ErrorCode.INTERN_INVALID, "trop longue");
        fails(() -> InternRules.reason(" "), ErrorCode.INTERN_INVALID, "Motif obligatoire");
        fails(() -> InternRules.reason("x".repeat(901)), ErrorCode.INTERN_INVALID, "Motif trop long");
    }

    static Internship existing() {
        return Internship.builder().id(1L).typeValueId(30L).subject("Refonte du portail").departmentId(5L).supervisorUserId(20L)
                .startDate(LocalDate.of(2026, 7, 1)).endDate(LocalDate.of(2026, 8, 31)).build();
    }
}
