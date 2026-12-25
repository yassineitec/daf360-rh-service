package com.daf360.rh.service;

import com.daf360.rh.domain.LeaveModificationRequest;
import com.daf360.rh.domain.enums.ModificationState;
import com.daf360.rh.domain.enums.ModificationType;
import com.daf360.rh.dto.leave.LeaveModificationDecision;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.repository.LeaveModificationRequestRepository;
import com.daf360.rh.security.PaysScopeContext;
import com.daf360.rh.security.TenantService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** HR approval of a change proposal goes through applyModification, whose payroll lock must abort it. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LeaveModificationServicePayrollLockTest {

    @Mock LeaveModificationRequestRepository repository;
    @Mock com.daf360.rh.repository.LeaveRequestRepository leaves;
    @Mock LeaveRequestService leaveService;
    @Mock WorkingDayCalculator workingDays;
    @Mock com.daf360.rh.mapper.LeaveRequestMapper mapper;
    @Mock TenantService tenantService;
    @Mock LeaveAccessGuard access;
    @Mock com.daf360.rh.notification.NotificationRoutingService routing;
    @Mock org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Mock com.daf360.rh.history.RequestHistoryRecorder historyRecorder;

    @InjectMocks LeaveModificationService service;

    @Test
    void hrApproval_onLockedMonth_isRefused_andProposalStaysPending() {
        LeaveModificationRequest req = LeaveModificationRequest.builder().id(3L).absenceId(1L).paysId(7L)
                .collaborateurId(101L).type(ModificationType.MODIFICATION).etat(ModificationState.PENDING_HR)
                .nouvelleDateDebut(LocalDate.of(2026, 12, 1)).nouvelleDateFin(LocalDate.of(2026, 12, 2))
                .nouveauTotal(new BigDecimal("2")).build();
        when(repository.findById(3L)).thenReturn(Optional.of(req));
        when(tenantService.getPaysScope()).thenReturn(new PaysScopeContext.Scope(true, Set.of()));
        when(leaveService.applyModification(any(), any(), any(), any(), any()))
                .thenThrow(new AppException(ErrorCode.PAYROLL_INPUT_LOCKED, "verrouillé"));

        LeaveModificationDecision d = new LeaveModificationDecision();
        d.setDecision(true);
        assertThatThrownBy(() -> service.decideAsHr(3L, d, 9L, "fr"))
                .isInstanceOf(AppException.class).hasMessage("verrouillé");
        assertThat(req.getEtat()).isEqualTo(ModificationState.PENDING_HR);
        verify(repository, never()).save(any());
    }
}
