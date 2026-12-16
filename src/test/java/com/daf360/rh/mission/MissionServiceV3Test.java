package com.daf360.rh.mission;

import com.daf360.rh.domain.Mission;
import com.daf360.rh.domain.MissionStatusHistory;
import com.daf360.rh.domain.enums.MissionExpenseStatus;
import com.daf360.rh.domain.enums.MissionScope;
import com.daf360.rh.domain.enums.MissionStatus;
import com.daf360.rh.dto.mission.CreateMissionRequest;
import com.daf360.rh.dto.mission.MissionDto;
import com.daf360.rh.dto.mission.MissionEligibleEmployeeDto;
import com.daf360.rh.dto.mission.MissionFilter;
import com.daf360.rh.dto.mission.PostponeMissionRequest;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.notification.NotificationEntityType;
import com.daf360.rh.notification.NotificationRoutingService;
import com.daf360.rh.notification.RoutingContext;
import com.daf360.rh.repository.MissionChangeRepository;
import com.daf360.rh.repository.MissionRepository;
import com.daf360.rh.repository.MissionStatusHistoryRepository;
import com.daf360.rh.security.PaysScopeContext;
import com.daf360.rh.security.TenantService;
import com.daf360.rh.service.MissionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Missions v3 (spécification) : cycle de vie de la mission — création, décision RH, report, modification, clôture. */
class MissionServiceV3Test {

    static final long PLANNER = 10L, EMPLOYEE = 20L, DESK = 30L, OTHER = 40L, TN = 179L, EG = 53L;

    MissionRepository missionRepo = mock(MissionRepository.class);
    MissionStatusHistoryRepository historyRepo = mock(MissionStatusHistoryRepository.class);
    MissionChangeRepository changeRepo = mock(MissionChangeRepository.class);
    TenantService tenantService = mock(TenantService.class);
    JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
    NotificationRoutingService notificationRoutingService = mock(NotificationRoutingService.class);
    MissionMapper mapper = mock(MissionMapper.class);
    MissionLookups lookups = mock(MissionLookups.class);
    com.daf360.rh.repository.MissionExpenseLineRepository lineRepo = mock(com.daf360.rh.repository.MissionExpenseLineRepository.class);

    MissionHistoryWriter history = new MissionHistoryWriter(historyRepo);
    MissionAccess access = new MissionAccess(tenantService);
    MissionChangeTracker tracker = new MissionChangeTracker(changeRepo);
    MissionService service = new MissionService(missionRepo, lineRepo, history, access, tracker, mapper, lookups,
            tenantService, jdbcTemplate, notificationRoutingService);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        when(tenantService.getPaysScope()).thenReturn(new PaysScopeContext.Scope(false, Set.of(TN)));
        when(missionRepo.save(any(Mission.class))).thenAnswer(inv -> {
            Mission m = inv.getArgument(0);
            if (m.getId() == null) m.setId(1L);
            return m;
        });
        when(missionRepo.findOverlapping(anyLong(), any(), any(), anyLong())).thenReturn(List.of());
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());
        when(jdbcTemplate.query(contains("is_employee"), any(RowMapper.class), anyLong()))
                .thenReturn(List.of(new MissionEligibleEmployeeDto(EMPLOYEE, "Employé", "e@x", "Ingénieur", TN),
                                    new MissionEligibleEmployeeDto(OTHER, "Autre", "o@x", "Ingénieur", TN)));
        when(jdbcTemplate.query(contains("SELECT pays_id FROM Users"), any(RowMapper.class), anyLong()))
                .thenReturn(List.of(TN));
        when(mapper.toDto(any(), anyBoolean())).thenAnswer(i -> dtoOf(i.getArgument(0)));
        when(mapper.toEmployeeDtos(anyList())).thenAnswer(i -> ((List<Mission>) i.getArgument(0)).stream()
                .map(MissionServiceV3Test::dtoOf).map(MissionMapper::toEmployeeView).toList());
        when(mapper.toEmployeeDto(any())).thenAnswer(i -> MissionMapper.toEmployeeView(dtoOf(i.getArgument(0))));
        when(mapper.toDtos(anyList())).thenAnswer(i -> ((List<Mission>) i.getArgument(0)).stream().map(MissionServiceV3Test::dtoOf).toList());
    }

    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    static void as(String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("x", null, authorities));
    }

    static MissionDto dtoOf(Mission m) {
        MissionDto d = new MissionDto();
        d.setId(m.getId());
        d.setStatus(m.getStatus());
        d.setExpenseStatus(m.getExpenseStatus());
        d.setExpenseCurrency("EUR");
        d.setExpenseTotal(java.math.BigDecimal.TEN);
        d.setExpenseLines(List.of(new com.daf360.rh.dto.mission.MissionExpenseLineDto()));
        d.setExpenseSubmittedBy(DESK);
        d.setExpenseSubmittedByName("Desk");
        d.setExpenseSubmittedAt(java.time.OffsetDateTime.now());
        d.setLastFinanceRefusal("non");
        d.setFinanceDecidedBy(OTHER);
        d.setFinanceDecidedByName("Fin");
        d.setFinanceDecidedAt(java.time.OffsetDateTime.now());
        d.setFinanceNotes("ok");
        return d;
    }

    static void assertNoExpenseData(MissionDto d) {
        assertThat(d.getExpenseStatus()).isNull();
        assertThat(d.getExpenseCurrency()).isNull();
        assertThat(d.getExpenseTotal()).isNull();
        assertThat(d.getExpenseLines()).isNull();
        assertThat(d.getExpenseSubmittedBy()).isNull();
        assertThat(d.getExpenseSubmittedByName()).isNull();
        assertThat(d.getExpenseSubmittedAt()).isNull();
        assertThat(d.getLastFinanceRefusal()).isNull();
        assertThat(d.getFinanceDecidedBy()).isNull();
        assertThat(d.getFinanceDecidedByName()).isNull();
        assertThat(d.getFinanceDecidedAt()).isNull();
        assertThat(d.getFinanceNotes()).isNull();
    }

    Mission mission(MissionStatus status, long paysId) {
        Mission m = Mission.builder().id(5L).paysId(paysId).employeeUserId(EMPLOYEE).createdBy(PLANNER)
                .title("Audit chantier").city("Sfax").scope(MissionScope.NATIONAL)
                .startDate(LocalDate.of(2026, 12, 20)).endDate(LocalDate.of(2026, 12, 22)).status(status).build();
        when(missionRepo.findById(5L)).thenReturn(Optional.of(m));
        when(missionRepo.findByIdForUpdate(5L)).thenReturn(Optional.of(m));
        return m;
    }

    static CreateMissionRequest request(LocalDate start, LocalDate end, String city) {
        CreateMissionRequest r = new CreateMissionRequest();
        r.setEmployeeUserId(EMPLOYEE);
        r.setTitle("Audit chantier");
        r.setStartDate(start);
        r.setEndDate(end);
        r.setScope(MissionScope.NATIONAL);
        r.setCity(city);
        return r;
    }

    static PostponeMissionRequest postpone(LocalDate start, LocalDate end, String reason) {
        PostponeMissionRequest r = new PostponeMissionRequest();
        r.setStartDate(start);
        r.setEndDate(end);
        r.setReason(reason);
        return r;
    }

    static ErrorCode codeOf(Throwable t) { return ((AppException) t).getErrorCode(); }

    private List<MissionStatusHistory> savedHistory() {
        ArgumentCaptor<MissionStatusHistory> c = ArgumentCaptor.forClass(MissionStatusHistory.class);
        verify(historyRepo, atLeastOnce()).save(c.capture());
        return c.getAllValues();
    }

    // 1
    @Test
    void create_pendingValidation_noResponsableNeeded() {
        as("RH_CREATE_MISSION");
        MissionDto dto = service.create(request(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 22), "Sfax"), PLANNER);

        assertThat(dto.getStatus()).isEqualTo(MissionStatus.PENDING_VALIDATION);
        MissionStatusHistory h = savedHistory().get(0);
        assertThat(h.getFromStatus()).isNull();
        assertThat(h.getToStatus()).isEqualTo("PENDING_VALIDATION");
        assertThat(h.getKind()).isEqualTo("MISSION");
        ArgumentCaptor<Mission> saved = ArgumentCaptor.forClass(Mission.class);
        verify(missionRepo).save(saved.capture());
        assertThat(saved.getValue().getPaysId()).isEqualTo(TN);
        assertThat(saved.getValue().getCreatedBy()).isEqualTo(PLANNER);
    }

    // 2
    @Test
    void validate_setsValidated_stampsDecider_andNotifies() {
        as("RH_VIEW_ALL_MISSIONS", "RH_VALIDATE_MISSION");
        Mission m = mission(MissionStatus.PENDING_VALIDATION, TN);

        service.validate(5L, DESK);

        assertThat(m.getStatus()).isEqualTo(MissionStatus.VALIDATED);
        assertThat(m.getDecidedBy()).isEqualTo(DESK);
        assertThat(m.getDecidedAt()).isNotNull();
        ArgumentCaptor<RoutingContext> ctx = ArgumentCaptor.forClass(RoutingContext.class);
        verify(notificationRoutingService).dispatchAfterCommit(ctx.capture());
        RoutingContext c = ctx.getValue();
        assertThat(c.getEventCode()).isEqualTo("MISSION_APPROVED");
        assertThat(c.getSubjectUserId()).isEqualTo(EMPLOYEE);
        assertThat(c.getEntityType()).isEqualTo(NotificationEntityType.MISSION);
        assertThat(c.getLink()).isEqualTo("/self-service");
        assertThat(c.getTemplateVars())
                .containsEntry("title", "Audit chantier")
                .containsEntry("type", "Nationale")
                .containsEntry("destination", "Sfax")
                .containsEntry("startDate", "20/12/2026")
                .containsEntry("endDate", "22/12/2026")
                .containsEntry("duration", "3")
                .containsEntry("details", "—");
    }

    // 3
    @Test
    void validate_byTheCreator_isAllowed() {
        as("RH_VIEW_MISSIONS", "RH_VALIDATE_MISSION");
        Mission m = mission(MissionStatus.PENDING_VALIDATION, TN);

        service.validate(5L, PLANNER);

        assertThat(m.getStatus()).isEqualTo(MissionStatus.VALIDATED);
    }

    // 4
    @Test
    void validate_withoutTheCode_forbidden() {
        as("RH_VIEW_ALL_MISSIONS");
        Mission m = mission(MissionStatus.PENDING_VALIDATION, TN);

        assertThatThrownBy(() -> service.validate(5L, DESK))
                .isInstanceOf(AppException.class).satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.FORBIDDEN));
        assertThat(m.getStatus()).isEqualTo(MissionStatus.PENDING_VALIDATION);
    }

    // 5
    @Test
    void validate_outsidePerimeter_notFound() {
        as("RH_VIEW_ALL_MISSIONS", "RH_VALIDATE_MISSION");
        mission(MissionStatus.PENDING_VALIDATION, EG);

        assertThatThrownBy(() -> service.validate(5L, DESK))
                .isInstanceOf(AppException.class).satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_NOT_FOUND));
        verifyNoInteractions(notificationRoutingService);
    }

    // 6
    @Test
    void refuse_needsReason_andIsOnlyFromPending() {
        as("RH_VIEW_ALL_MISSIONS", "RH_REFUSE_MISSION");
        Mission m = mission(MissionStatus.PENDING_VALIDATION, TN);
        assertThatThrownBy(() -> service.refuse(5L, "  ", DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_REASON_REQUIRED));

        service.refuse(5L, "Budget gelé", DESK);
        assertThat(m.getStatus()).isEqualTo(MissionStatus.REFUSED);
        assertThat(m.getDecisionReason()).isEqualTo("Budget gelé");
        assertThat(m.getDecidedBy()).isEqualTo(DESK);

        mission(MissionStatus.VALIDATED, TN);
        assertThatThrownBy(() -> service.refuse(5L, "Trop tard", DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_INVALID_TRANSITION));
        verifyNoInteractions(notificationRoutingService);
    }

    // 7
    @Test
    @SuppressWarnings("unchecked")
    void postpone_validatedMission_backToPending_tracksDates_andPullsBackPendingExpenses() {
        as("RH_VIEW_ALL_MISSIONS", "RH_POSTPONE_MISSION");
        Mission m = mission(MissionStatus.VALIDATED, TN);
        m.setExpenseStatus(MissionExpenseStatus.PENDING_FINANCE);

        service.postpone(5L, postpone(LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 12), "Client absent"), DESK);

        assertThat(m.getStatus()).isEqualTo(MissionStatus.PENDING_VALIDATION);
        assertThat(m.getExpenseStatus()).isEqualTo(MissionExpenseStatus.DRAFT);
        assertThat(m.getStartDate()).isEqualTo(LocalDate.of(2027, 1, 10));
        verify(changeRepo).saveAll(argThat(l -> ((List<?>) l).size() == 2));
        List<MissionStatusHistory> h = savedHistory();
        assertThat(h).anySatisfy(e -> {
            assertThat(e.getKind()).isEqualTo("MISSION");
            assertThat(e.getFromStatus()).isEqualTo("VALIDATED");
            assertThat(e.getToStatus()).isEqualTo("PENDING_VALIDATION");
            assertThat(e.getNotes()).contains("Client absent");
        });
        assertThat(h).anySatisfy(e -> {
            assertThat(e.getKind()).isEqualTo("EXPENSES");
            assertThat(e.getFromStatus()).isEqualTo("PENDING_FINANCE");
            assertThat(e.getToStatus()).isEqualTo("DRAFT");
        });
    }

    // 7 bis
    @Test
    void postpone_keepsFinanceValidatedExpenses() {
        as("RH_VIEW_ALL_MISSIONS", "RH_POSTPONE_MISSION");
        Mission m = mission(MissionStatus.VALIDATED, TN);
        m.setExpenseStatus(MissionExpenseStatus.FINANCE_VALIDATED);

        service.postpone(5L, postpone(LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 12), "Client absent"), DESK);

        assertThat(m.getExpenseStatus()).isEqualTo(MissionExpenseStatus.FINANCE_VALIDATED);
        assertThat(savedHistory()).noneMatch(e -> "EXPENSES".equals(e.getKind()));
    }

    // 8
    @Test
    void postpone_refused_isInvalid_reasonAndPeriodChecked() {
        as("RH_VIEW_ALL_MISSIONS", "RH_POSTPONE_MISSION");
        mission(MissionStatus.REFUSED, TN);
        assertThatThrownBy(() -> service.postpone(5L, postpone(LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 12), "x"), DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_INVALID_TRANSITION));

        mission(MissionStatus.PENDING_VALIDATION, TN);
        assertThatThrownBy(() -> service.postpone(5L, postpone(LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 12), " "), DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_REASON_REQUIRED));
        assertThatThrownBy(() -> service.postpone(5L, postpone(LocalDate.of(2027, 1, 12), LocalDate.of(2027, 1, 10), "x"), DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_INVALID_PERIOD));
    }

    // 9
    @Test
    void revalidate_afterPostpone_notifiesAgain() {
        as("RH_VIEW_ALL_MISSIONS", "RH_POSTPONE_MISSION", "RH_VALIDATE_MISSION");
        Mission m = mission(MissionStatus.VALIDATED, TN);

        service.postpone(5L, postpone(LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 12), "Client absent"), DESK);
        verifyNoInteractions(notificationRoutingService);

        service.validate(5L, DESK);
        assertThat(m.getStatus()).isEqualTo(MissionStatus.VALIDATED);
        ArgumentCaptor<RoutingContext> ctx = ArgumentCaptor.forClass(RoutingContext.class);
        verify(notificationRoutingService, times(1)).dispatchAfterCommit(ctx.capture());
        assertThat(ctx.getValue().getTemplateVars()).containsEntry("startDate", "10/01/2027");
    }

    // 10
    @Test
    void edit_validated_cannotChangeDatesOrEmployee() {
        as("RH_VIEW_ALL_MISSIONS", "RH_EDIT_MISSION");
        Mission m = mission(MissionStatus.VALIDATED, TN);

        assertThatThrownBy(() -> service.update(5L, request(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 23), "Sfax"), DESK))
                .satisfies(e -> {
                    assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_INVALID_TRANSITION);
                    assertThat(e.getMessage()).contains("Reporter");
                });
        CreateMissionRequest otherEmployee = request(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 22), "Sfax");
        otherEmployee.setEmployeeUserId(OTHER);
        assertThatThrownBy(() -> service.update(5L, otherEmployee, DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_INVALID_TRANSITION));

        service.update(5L, request(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 22), "Sousse"), DESK);

        assertThat(m.getCity()).isEqualTo("Sousse");
        assertThat(m.getStatus()).isEqualTo(MissionStatus.VALIDATED);
        verify(changeRepo).saveAll(argThat(l -> ((List<?>) l).size() == 1));
    }

    // 11
    @Test
    void edit_pending_canChangeEverything_overlapChecked() {
        as("RH_VIEW_ALL_MISSIONS", "RH_EDIT_MISSION");
        Mission m = mission(MissionStatus.PENDING_VALIDATION, TN);
        Mission clash = Mission.builder().id(9L).title("Autre").startDate(LocalDate.of(2027, 2, 1)).endDate(LocalDate.of(2027, 2, 5)).build();
        when(missionRepo.findOverlapping(eq(EMPLOYEE), eq(LocalDate.of(2027, 2, 2)), any(), eq(5L))).thenReturn(List.of(clash));

        assertThatThrownBy(() -> service.update(5L, request(LocalDate.of(2027, 2, 2), LocalDate.of(2027, 2, 3), "Sfax"), DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_OVERLAP));

        CreateMissionRequest moved = request(LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 4), "Sfax");
        moved.setEmployeeUserId(OTHER);
        service.update(5L, moved, DESK);
        assertThat(m.getEmployeeUserId()).isEqualTo(OTHER);
        assertThat(m.getStartDate()).isEqualTo(LocalDate.of(2027, 3, 1));
        verify(changeRepo).saveAll(argThat(l -> ((List<?>) l).size() == 3));
    }

    // 12
    @Test
    void edit_refusedOrCompleted_isInvalid() {
        as("RH_VIEW_ALL_MISSIONS", "RH_EDIT_MISSION");
        mission(MissionStatus.REFUSED, TN);
        assertThatThrownBy(() -> service.update(5L, request(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 22), "Sousse"), DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_INVALID_TRANSITION));
        mission(MissionStatus.COMPLETED, TN);
        assertThatThrownBy(() -> service.update(5L, request(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 22), "Sousse"), DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_INVALID_TRANSITION));
    }

    // 13
    @Test
    void listVisible_personal_onlyCreated_filtersInMemory() {
        as("RH_VIEW_MISSIONS");
        Mission pending = Mission.builder().id(1L).createdBy(PLANNER).employeeUserId(EMPLOYEE).scope(MissionScope.NATIONAL)
                .status(MissionStatus.PENDING_VALIDATION).startDate(LocalDate.of(2026, 12, 1)).endDate(LocalDate.of(2026, 12, 3)).build();
        Mission refused = Mission.builder().id(2L).createdBy(PLANNER).employeeUserId(EMPLOYEE).scope(MissionScope.NATIONAL)
                .status(MissionStatus.REFUSED).startDate(LocalDate.of(2026, 12, 1)).endDate(LocalDate.of(2026, 12, 3)).build();
        Mission january = Mission.builder().id(3L).createdBy(PLANNER).employeeUserId(EMPLOYEE).scope(MissionScope.INTERNATIONAL)
                .status(MissionStatus.VALIDATED).startDate(LocalDate.of(2027, 1, 5)).endDate(LocalDate.of(2027, 1, 7)).build();
        when(missionRepo.findByCreatedByOrderByStartDateDesc(PLANNER)).thenReturn(List.of(pending, refused, january));

        List<MissionDto> rows = service.list(new MissionFilter(List.of(TN), null, null,
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31),
                List.of(MissionStatus.PENDING_VALIDATION, MissionStatus.VALIDATED)), PLANNER);

        assertThat(rows).extracting(MissionDto::getId).containsExactly(1L);
        verify(missionRepo, never()).findByPaysIdInOrderByStartDateDesc(any());
        verify(missionRepo, never()).findAllByOrderByStartDateDesc();

        assertThat(service.list(new MissionFilter(null, null, MissionScope.INTERNATIONAL, null, null, null), PLANNER))
                .extracting(MissionDto::getId).containsExactly(3L);
    }

    // 13 bis
    @Test
    void list_byCountry_readsTheRoleScope() {
        as("RH_VIEW_ALL_MISSIONS");
        when(tenantService.resolvePaysList(any())).thenReturn(List.of(TN));
        service.list(new MissionFilter(null, null, null, null, null, null), OTHER);
        verify(missionRepo).findByPaysIdInOrderByStartDateDesc(List.of(TN));
        verify(missionRepo, never()).findByCreatedByOrderByStartDateDesc(anyLong());
    }

    // 13 ter
    @Test
    void detail_personalStranger_notFound_desk_inScope_ok() {
        mission(MissionStatus.VALIDATED, TN);
        as("RH_VIEW_MISSIONS");
        assertThat(service.getById(5L, PLANNER).getId()).isEqualTo(5L);
        assertThatThrownBy(() -> service.getById(5L, OTHER))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_NOT_FOUND));
        as("FACT_APPROVE_MISSION_COST");
        mission(MissionStatus.VALIDATED, TN).setExpenseStatus(MissionExpenseStatus.PENDING_FINANCE);
        assertThat(service.getById(5L, OTHER).getId()).isEqualTo(5L);
        mission(MissionStatus.VALIDATED, EG).setExpenseStatus(MissionExpenseStatus.PENDING_FINANCE);
        assertThatThrownBy(() -> service.getById(5L, OTHER))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_NOT_FOUND));
    }

    // 14
    @Test
    void myMissions_onlyValidatedOrCompleted() {
        service.listMine(EMPLOYEE);
        verify(missionRepo).findVisibleToEmployee(EMPLOYEE);

        mission(MissionStatus.PENDING_VALIDATION, TN);
        assertThatThrownBy(() -> service.getForEmployee(5L, EMPLOYEE))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_NOT_FOUND));
        mission(MissionStatus.VALIDATED, TN);
        assertThat(service.getForEmployee(5L, EMPLOYEE).getId()).isEqualTo(5L);
        assertThatThrownBy(() -> service.getForEmployee(5L, OTHER))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_NOT_FOUND));
    }

    // 15
    @Test
    void complete_job_movesValidatedPastEndDate() {
        Mission m = Mission.builder().id(8L).status(MissionStatus.VALIDATED)
                .startDate(LocalDate.of(2026, 12, 20)).endDate(LocalDate.of(2026, 12, 22)).build();
        when(missionRepo.findByStatusAndEndDateBefore(MissionStatus.VALIDATED, LocalDate.of(2026, 12, 23))).thenReturn(List.of(m));

        int n = service.completeFinished(LocalDate.of(2026, 12, 23));

        assertThat(n).isEqualTo(1);
        assertThat(m.getStatus()).isEqualTo(MissionStatus.COMPLETED);
        MissionStatusHistory h = savedHistory().get(0);
        assertThat(h.getActorUserId()).isNull();
        assertThat(h.getFromStatus()).isEqualTo("VALIDATED");
        assertThat(h.getToStatus()).isEqualTo("COMPLETED");
    }

    // -- Review fixes (2026-12-16) --

    @Test
    void selfService_listAndDetail_hideAllExpenseData() {
        Mission m = mission(MissionStatus.VALIDATED, TN);
        m.setExpenseStatus(MissionExpenseStatus.FINANCE_VALIDATED);
        when(missionRepo.findVisibleToEmployee(EMPLOYEE)).thenReturn(List.of(m));

        List<MissionDto> mine = service.listMine(EMPLOYEE);
        assertThat(mine).hasSize(1);
        assertNoExpenseData(mine.get(0));
        assertNoExpenseData(service.getForEmployee(5L, EMPLOYEE));
        // the employee path never asks for the full (expense-carrying) mapping
        verify(mapper, never()).toDtos(anyList());
        verify(mapper, never()).toDto(any(), anyBoolean());
    }

    @Test
    void financeOnly_readsOnlySubmittedOrFinanceValidatedExpenses() {
        as("FACT_APPROVE_MISSION_COST");
        Mission m = mission(MissionStatus.VALIDATED, TN);
        assertThatThrownBy(() -> service.getById(5L, OTHER))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_NOT_FOUND));
        m.setExpenseStatus(MissionExpenseStatus.DRAFT);
        assertThatThrownBy(() -> service.getById(5L, OTHER))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_NOT_FOUND));
        m.setExpenseStatus(MissionExpenseStatus.PENDING_FINANCE);
        assertThat(service.getById(5L, OTHER).getId()).isEqualTo(5L);
        m.setExpenseStatus(MissionExpenseStatus.FINANCE_VALIDATED);
        assertThat(service.getById(5L, OTHER).getId()).isEqualTo(5L);

        // the expenses desk reads any mission of its country scope
        as("RH_MANAGE_MISSION_BILLETERIE");
        m.setExpenseStatus(null);
        assertThat(service.getById(5L, OTHER).getId()).isEqualTo(5L);
    }

    @Test
    void refuse_blockedWhenExpensesAreFinanceValidated_allowedWithDraft() {
        as("RH_VIEW_ALL_MISSIONS", "RH_REFUSE_MISSION");
        Mission m = mission(MissionStatus.PENDING_VALIDATION, TN);
        m.setExpenseStatus(MissionExpenseStatus.FINANCE_VALIDATED);
        assertThatThrownBy(() -> service.refuse(5L, "Annulée", DESK))
                .satisfies(e -> {
                    assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_INVALID_TRANSITION);
                    assertThat(e.getMessage()).contains("Frais déjà validés par la finance");
                });
        assertThat(m.getStatus()).isEqualTo(MissionStatus.PENDING_VALIDATION);

        m.setExpenseStatus(MissionExpenseStatus.DRAFT);
        service.refuse(5L, "Annulée", DESK);
        assertThat(m.getStatus()).isEqualTo(MissionStatus.REFUSED);
        assertThat(m.getExpenseStatus()).isEqualTo(MissionExpenseStatus.DRAFT);
    }

    @Test
    void postpone_recordsTheDecision_andValidateClearsTheReason() {
        as("RH_VIEW_ALL_MISSIONS", "RH_POSTPONE_MISSION", "RH_VALIDATE_MISSION");
        Mission m = mission(MissionStatus.VALIDATED, TN);
        m.setDecidedBy(PLANNER);

        service.postpone(5L, postpone(LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 12), "  Client absent  "), DESK);
        assertThat(m.getDecidedBy()).isEqualTo(DESK);
        assertThat(m.getDecidedAt()).isNotNull();
        assertThat(m.getDecisionReason()).isEqualTo("Client absent");

        service.validate(5L, OTHER);
        assertThat(m.getDecidedBy()).isEqualTo(OTHER);
        assertThat(m.getDecisionReason()).isNull();
    }

    @Test
    void reasons_longerThan900_areRejected() {
        as("RH_VIEW_ALL_MISSIONS", "RH_POSTPONE_MISSION", "RH_REFUSE_MISSION");
        mission(MissionStatus.PENDING_VALIDATION, TN);
        String tooLong = "x".repeat(901);
        assertThatThrownBy(() -> service.refuse(5L, tooLong, DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_REASON_TOO_LONG));
        assertThatThrownBy(() -> service.postpone(5L, postpone(LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 12), tooLong), DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_REASON_TOO_LONG));
        service.refuse(5L, "x".repeat(900), DESK);
    }

    // -- Code-quality review (2026-12-16) --

    @Test
    void writes_loadTheMissionLocked() {
        as("RH_VIEW_ALL_MISSIONS", "RH_VALIDATE_MISSION");
        mission(MissionStatus.PENDING_VALIDATION, TN);
        service.validate(5L, DESK);
        verify(missionRepo).findByIdForUpdate(5L);
        verify(missionRepo, never()).findById(anyLong());
    }

    @Test
    void edit_employeeChange_rejectedOnceExpensesExist() {
        as("RH_VIEW_ALL_MISSIONS", "RH_EDIT_MISSION");
        Mission m = mission(MissionStatus.PENDING_VALIDATION, TN);
        m.setExpenseStatus(MissionExpenseStatus.DRAFT);
        CreateMissionRequest other = request(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 22), "Sfax");
        other.setEmployeeUserId(OTHER);
        assertThatThrownBy(() -> service.update(5L, other, DESK))
                .satisfies(e -> {
                    assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_INVALID_TRANSITION);
                    assertThat(e.getMessage()).contains("Des frais sont saisis");
                });

        m.setExpenseStatus(null);
        when(lineRepo.existsByMissionId(5L)).thenReturn(true);
        assertThatThrownBy(() -> service.update(5L, other, DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_INVALID_TRANSITION));
        assertThat(m.getEmployeeUserId()).isEqualTo(EMPLOYEE);
    }

    @Test
    @SuppressWarnings("unchecked")
    void edit_employeeChange_reDerivesThePays() {
        as("RH_VIEW_ALL_MISSIONS", "RH_EDIT_MISSION");
        Mission m = mission(MissionStatus.PENDING_VALIDATION, TN);
        when(jdbcTemplate.query(contains("SELECT pays_id FROM Users"), any(RowMapper.class), eq(OTHER))).thenReturn(List.of(EG));
        CreateMissionRequest other = request(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 22), "Sfax");
        other.setEmployeeUserId(OTHER);

        service.update(5L, other, DESK);

        assertThat(m.getEmployeeUserId()).isEqualTo(OTHER);
        assertThat(m.getPaysId()).isEqualTo(EG);
    }

    @Test
    void edit_pendingDates_pullBackOnlyExpensesPendingFinance_likePostpone() {
        as("RH_VIEW_ALL_MISSIONS", "RH_EDIT_MISSION");
        Mission pending = mission(MissionStatus.PENDING_VALIDATION, TN);
        pending.setExpenseStatus(MissionExpenseStatus.PENDING_FINANCE);
        service.update(5L, request(LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 23), "Sfax"), DESK);
        assertThat(pending.getExpenseStatus()).isEqualTo(MissionExpenseStatus.DRAFT);

        Mission validated = mission(MissionStatus.PENDING_VALIDATION, TN);
        validated.setExpenseStatus(MissionExpenseStatus.FINANCE_VALIDATED);
        service.update(5L, request(LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 23), "Sfax"), DESK);
        assertThat(validated.getExpenseStatus()).isEqualTo(MissionExpenseStatus.FINANCE_VALIDATED);

        assertThat(savedHistory()).filteredOn(h -> "EXPENSES".equals(h.getKind()))
                .singleElement()
                .satisfies(h -> {
                    assertThat(h.getFromStatus()).isEqualTo("PENDING_FINANCE");
                    assertThat(h.getToStatus()).isEqualTo("DRAFT");
                    assertThat(h.getNotes()).isEqualTo("Dates modifiées : frais retirés de la validation financière");
                });
    }

    @Test
    void edit_pendingWithoutDateChange_keepsFinanceValidatedExpenses() {
        as("RH_VIEW_ALL_MISSIONS", "RH_EDIT_MISSION");
        Mission m = mission(MissionStatus.PENDING_VALIDATION, TN);
        m.setExpenseStatus(MissionExpenseStatus.FINANCE_VALIDATED);
        service.update(5L, request(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 22), "Sousse"), DESK);
        assertThat(m.getExpenseStatus()).isEqualTo(MissionExpenseStatus.FINANCE_VALIDATED);
    }

    @Test
    @SuppressWarnings("unchecked")
    void create_employeeWithoutPays_isRejected() {
        as("RH_CREATE_MISSION");
        when(jdbcTemplate.query(contains("SELECT pays_id FROM Users"), any(RowMapper.class), eq(EMPLOYEE))).thenReturn(List.of());
        assertThatThrownBy(() -> service.create(request(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 22), "Sfax"), PLANNER))
                .satisfies(e -> {
                    assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_EMPLOYEE_NO_PAYS);
                    assertThat(codeOf(e).getStatus().value()).isEqualTo(400);
                });
        verify(missionRepo, never()).save(any());
    }

    @Test
    void calendars_rejectAnInvertedWindow() {
        as("RH_VIEW_ALL_MISSIONS");
        assertThatThrownBy(() -> service.calendar(new MissionFilter(null, null, null,
                LocalDate.of(2027, 2, 1), LocalDate.of(2027, 1, 1), null), DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_INVALID_PERIOD));
        assertThatThrownBy(() -> service.myCalendar(EMPLOYEE, LocalDate.of(2027, 2, 1), LocalDate.of(2027, 1, 1)))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_INVALID_PERIOD));
    }
}
