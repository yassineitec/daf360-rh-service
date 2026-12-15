package com.daf360.rh.mission;

import com.daf360.rh.domain.Mission;
import com.daf360.rh.domain.MissionExpense;
import com.daf360.rh.domain.enums.MissionScope;
import com.daf360.rh.domain.enums.MissionStatus;
import com.daf360.rh.dto.mission.CreateMissionRequest;
import com.daf360.rh.dto.mission.MissionDto;
import com.daf360.rh.dto.mission.MissionEligibleEmployeeDto;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.notification.NotificationEntityType;
import com.daf360.rh.notification.NotificationRoutingService;
import com.daf360.rh.notification.RoutingContext;
import com.daf360.rh.repository.MissionChangeRequestRepository;
import com.daf360.rh.repository.MissionExpenseRepository;
import com.daf360.rh.repository.MissionRepository;
import com.daf360.rh.repository.MissionStatusHistoryRepository;
import com.daf360.rh.security.PaysScopeContext;
import com.daf360.rh.security.TenantService;
import com.daf360.rh.service.MissionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Missions circuit v2 (V154): request validation, scoped « Missions » page, finance scope, notification. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MissionServiceWorkflowV2Test {

    @Mock MissionRepository missionRepo;
    @Mock MissionExpenseRepository expenseRepo;
    @Mock MissionChangeRequestRepository changeRepo;
    @Mock MissionStatusHistoryRepository historyRepo;
    @Mock TenantService tenantService;
    @Mock JdbcTemplate jdbcTemplate;
    @Mock NotificationRoutingService notificationRoutingService;
    @InjectMocks MissionService service;

    static final long PLANNER = 10L, EMPLOYEE = 20L, DESK = 30L, OTHER = 40L, TN = 179L, EG = 53L;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        when(tenantService.getPaysScope()).thenReturn(new PaysScopeContext.Scope(false, Set.of(TN)));
        when(missionRepo.save(any(Mission.class))).thenAnswer(inv -> {
            Mission m = inv.getArgument(0);
            if (m.getId() == null) m.setId(1L);
            return m;
        });
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void as(String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("x", null, authorities));
    }

    private Mission mission(MissionStatus status, long paysId) {
        Mission m = Mission.builder().id(5L).paysId(paysId).employeeUserId(EMPLOYEE).createdBy(PLANNER)
                .title("Audit chantier").city("Sfax").scope(MissionScope.NATIONAL)
                .startDate(LocalDate.of(2026, 12, 20)).endDate(LocalDate.of(2026, 12, 22)).status(status).build();
        when(missionRepo.findById(5L)).thenReturn(Optional.of(m));
        return m;
    }

    @Test
    @SuppressWarnings("unchecked")
    void create_startsAsARequest_pendingValidation() {
        when(jdbcTemplate.query(contains("is_employee"), any(RowMapper.class), eq(PLANNER)))
                .thenReturn(List.of(new MissionEligibleEmployeeDto(EMPLOYEE, "Employé", "e@x", "Ingénieur", TN)));
        when(jdbcTemplate.query(contains("SELECT pays_id FROM Users"), any(RowMapper.class), eq(EMPLOYEE)))
                .thenReturn(List.of(TN));
        when(missionRepo.findOverlapping(anyLong(), any(), any(), anyLong())).thenReturn(List.of());
        CreateMissionRequest req = new CreateMissionRequest();
        req.setEmployeeUserId(EMPLOYEE);
        req.setResponsableName("Contact externe");
        req.setTitle("Audit chantier");
        req.setStartDate(LocalDate.of(2026, 12, 20));
        req.setEndDate(LocalDate.of(2026, 12, 22));
        req.setScope(MissionScope.NATIONAL);
        req.setCity("Sfax");

        MissionDto dto = service.create(req, PLANNER);

        assertThat(dto.getStatus()).isEqualTo(MissionStatus.PENDING_VALIDATION);
    }

    @Test
    void validateRequest_movesToPendingHr_andStampsTheValidator() {
        Mission m = mission(MissionStatus.PENDING_VALIDATION, TN);

        service.validateRequest(5L, null, DESK);

        assertThat(m.getStatus()).isEqualTo(MissionStatus.PENDING_HR);
        assertThat(m.getRequestValidatedBy()).isEqualTo(DESK);
        assertThat(m.getRequestValidatedAt()).isNotNull();
    }

    @Test
    void validateRequest_fourEyes_refusesTheEmployeeAndThePlanner() {
        mission(MissionStatus.PENDING_VALIDATION, TN);
        assertThatThrownBy(() -> service.validateRequest(5L, null, EMPLOYEE)).isInstanceOf(AppException.class);
        assertThatThrownBy(() -> service.validateRequest(5L, null, PLANNER)).isInstanceOf(AppException.class);
    }

    @Test
    void validateRequest_outsideCountryScope_isForbidden() {
        mission(MissionStatus.PENDING_VALIDATION, EG);
        assertThatThrownBy(() -> service.validateRequest(5L, null, DESK))
                .isInstanceOf(AppException.class)
                .satisfies(ex -> assertThat(((AppException) ex).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
    }

    @Test
    void rejectRequest_needsAReason_andEndsRejectedHr() {
        Mission m = mission(MissionStatus.PENDING_VALIDATION, TN);
        assertThatThrownBy(() -> service.rejectRequest(5L, " ", DESK)).isInstanceOf(AppException.class);

        service.rejectRequest(5L, "Budget gelé", DESK);

        assertThat(m.getStatus()).isEqualTo(MissionStatus.REJECTED_HR);
        assertThat(m.getHrNotes()).isEqualTo("Budget gelé");
    }

    @Test
    void validateRequest_onAlreadyValidatedMission_isAnInvalidTransition() {
        mission(MissionStatus.PENDING_HR, TN);
        assertThatThrownBy(() -> service.validateRequest(5L, null, DESK)).isInstanceOf(AppException.class);
    }

    @Test
    void plannerMayCancel_whileRequestPendingOrToPrice_notAfter() {
        Mission m = mission(MissionStatus.PENDING_VALIDATION, TN);
        service.cancelByManager(5L, "Annulée", PLANNER);
        assertThat(m.getStatus()).isEqualTo(MissionStatus.CANCELLED);

        mission(MissionStatus.PENDING_FINANCE, TN);
        assertThatThrownBy(() -> service.cancelByManager(5L, "Trop tard", PLANNER)).isInstanceOf(AppException.class);
    }

    @Test
    void missionsPage_viewAll_readsTheCountryScope() {
        as("RH_VIEW_ALL_MISSIONS");
        when(tenantService.resolvePaysList(any())).thenReturn(List.of(TN));

        service.listVisible(OTHER, null);

        verify(missionRepo).findByPaysIdInOrderByStartDateDesc(List.of(TN));
        verify(missionRepo, never()).findInvolving(anyLong());
    }

    @Test
    void missionsPage_withoutViewAll_readsOnlyTheCallersMissions() {
        as("RH_VIEW_MISSIONS");

        service.listVisible(OTHER, List.of(TN));

        verify(missionRepo).findInvolving(OTHER);
        verify(missionRepo, never()).findByPaysIdInOrderByStartDateDesc(any());
    }

    @Test
    void detail_involvedViewer_allowed_strangerWithoutViewAll_forbidden() {
        mission(MissionStatus.APPROVED, TN);
        as("RH_VIEW_MISSIONS");
        assertThat(service.getById(5L, EMPLOYEE).getId()).isEqualTo(5L);
        assertThatThrownBy(() -> service.getById(5L, OTHER)).isInstanceOf(AppException.class);

        as("RH_VIEW_ALL_MISSIONS");
        assertThat(service.getById(5L, OTHER).getId()).isEqualTo(5L);
    }

    @Test
    void toHandle_queue_usesTheNewSet() {
        when(tenantService.resolvePaysList(any())).thenReturn(List.of(TN));
        service.listPendingHr(null);
        verify(missionRepo).findToHandle(eq(List.of(TN)), any(LocalDate.class));
    }

    @Test
    void financeApproval_outsideCountryScope_isForbidden() {
        mission(MissionStatus.PENDING_FINANCE, EG);
        assertThatThrownBy(() -> service.approveByFinance(5L, null, DESK)).isInstanceOf(AppException.class);
        verifyNoInteractions(notificationRoutingService);
    }

    @Test
    void financeApproval_notifiesTheEmployee_withTheMissionDetails() {
        Mission m = mission(MissionStatus.PENDING_FINANCE, TN);
        when(expenseRepo.findByMissionId(5L)).thenReturn(Optional.of(MissionExpense.builder().missionId(5L)
                .transportMode("AVION").ticketReference("TK-1").hotelName("Hôtel Test").nights(2)
                .reservationNumber("R-9").cashPickupDate(LocalDate.of(2026, 12, 18))
                .totalEstimatedCost(BigDecimal.TEN).build()));

        service.approveByFinance(5L, "OK", DESK);

        assertThat(m.getStatus()).isEqualTo(MissionStatus.APPROVED);
        ArgumentCaptor<RoutingContext> ctx = ArgumentCaptor.forClass(RoutingContext.class);
        verify(notificationRoutingService).dispatchAfterCommit(ctx.capture());
        RoutingContext c = ctx.getValue();
        assertThat(c.getEventCode()).isEqualTo("MISSION_APPROVED");
        assertThat(c.getSubjectUserId()).isEqualTo(EMPLOYEE);
        assertThat(c.getEntityType()).isEqualTo(NotificationEntityType.MISSION);
        assertThat(c.getLink()).isEqualTo("/self-service");
        assertThat(c.getTemplateVars())
                .containsEntry("title", "Audit chantier")
                .containsEntry("startDate", "20/12/2026")
                .containsEntry("endDate", "22/12/2026")
                .containsEntry("destination", "Sfax")
                .containsEntry("transport", "Avion")
                .containsEntry("ticket", "TK-1")
                .containsEntry("hotel", "Hôtel Test — 2 nuit(s)")
                .containsEntry("cashPickupDate", "18/12/2026")
                .containsEntry("documentPickupDate", "—");
    }
}
