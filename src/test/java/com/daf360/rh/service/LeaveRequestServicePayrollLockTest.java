package com.daf360.rh.service;

import com.daf360.rh.domain.AbsenceType;
import com.daf360.rh.domain.LeaveRequest;
import com.daf360.rh.domain.enums.DemandeEtat;
import com.daf360.rh.domain.enums.LeaveCategory;
import com.daf360.rh.dto.leave.BulkApproveResultDto;
import com.daf360.rh.dto.leave.LeaveDecisionRequest;
import com.daf360.rh.dto.leave.LeaveRequestCreate;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.history.RequestHistoryRecorder;
import com.daf360.rh.notification.NotificationRoutingService;
import com.daf360.rh.payrolllock.PayrollInputGuard;
import com.daf360.rh.repository.AbsenceTypeRepository;
import com.daf360.rh.repository.LeaveRequestRepository;
import com.daf360.rh.security.TenantService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Payroll-lock guards on the congé write paths (payroll closure step 2, spec §1.4). */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LeaveRequestServicePayrollLockTest {

    private static final Long PAYS = 7L;
    private static final LocalDate D1 = LocalDate.of(2026, 11, 10);
    private static final LocalDate D2 = LocalDate.of(2026, 11, 12);

    @Mock LeaveRequestRepository repository;
    @Mock RequestHistoryRecorder historyRecorder;
    @Mock AbsenceTypeRepository absenceTypes;
    @Mock LeaveApproverService approvers;
    @Mock WorkingDayCalculator workingDays;
    @Mock JdbcTemplate jdbcTemplate;
    @Mock TenantService tenantService;
    @Mock EmployeeDocumentService documents;
    @Mock NotificationRoutingService routing;
    @Mock HalfDayCutoffService halfDays;
    @Mock LeaveAccessGuard access;
    @Mock PayrollInputGuard payrollGuard;

    @InjectMocks LeaveRequestService service;

    private final AbsenceType conge = AbsenceType.builder().id(1L).code("CONGE")
            .tracksBalance(true).balanceField("CONGE").build();

    @BeforeEach
    void setUp() {
        when(access.paysOf(any(), any())).thenAnswer(i -> i.getArgument(0) != null ? i.getArgument(0) : PAYS);
        when(absenceTypes.findByCode("CONGE")).thenReturn(Optional.of(conge));
        when(approvers.canDecide(any(), any(), any())).thenReturn(true);
        when(repository.save(any(LeaveRequest.class))).thenAnswer(i -> i.getArgument(0));
        when(jdbcTemplate.queryForObject(anyString(), eq(Double.class), any())).thenReturn(30d);
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);
    }

    private LeaveRequest leave(Long id, DemandeEtat etat) {
        return LeaveRequest.builder().id(id).collaborateurId(100L + id).responsableId(5L)
                .paysId(PAYS).type("CONGE").category(LeaveCategory.MULTIPLE_DAYS)
                .dateDebut(D1).dateFin(D2).totalJours(new BigDecimal("3")).etatDemande(etat).build();
    }

    private static AppException locked() {
        return new AppException(ErrorCode.PAYROLL_INPUT_LOCKED, "Saisie verrouillée : la paie de 11/2026 est clôturée — demandez sa réouverture.");
    }

    private static LeaveDecisionRequest approve() {
        LeaveDecisionRequest d = new LeaveDecisionRequest();
        d.setApproved(true);
        return d;
    }

    private static LeaveRequestCreate dto(LocalDate from, LocalDate to) {
        LeaveRequestCreate d = new LeaveRequestCreate();
        d.setType("CONGE");
        d.setCategory(LeaveCategory.MULTIPLE_DAYS);
        d.setDateDebut(from);
        d.setDateFin(to);
        d.setResponsableId(5L);
        return d;
    }

    @Test
    void approve_isGuarded_beforeAnyBalanceMove() {
        when(repository.findById(1L)).thenReturn(Optional.of(leave(1L, DemandeEtat.EN_ATTENTE)));
        doThrow(locked()).when(payrollGuard).requireOpen(PAYS, D1, D2);

        assertThatThrownBy(() -> service.decide(1L, approve(), 5L, false))
                .isInstanceOf(AppException.class)
                .satisfies(e -> assertThat(((AppException) e).getErrorCode()).isEqualTo(ErrorCode.PAYROLL_INPUT_LOCKED));
        verify(jdbcTemplate, never()).update(anyString(), any(Object[].class));
        verify(repository, never()).save(any());
    }

    @Test
    void approve_whenOpen_debitsAndValidates() {
        when(repository.findById(1L)).thenReturn(Optional.of(leave(1L, DemandeEtat.EN_ATTENTE)));
        LeaveRequest saved = service.decide(1L, approve(), 5L, false);
        assertThat(saved.getEtatDemande()).isEqualTo(DemandeEtat.VALIDE);
        verify(payrollGuard).requireOpen(PAYS, D1, D2);
        verify(jdbcTemplate).update(anyString(), any(Object[].class)); // the debit really happened
    }

    @Test
    void refuse_isNotGuarded() {
        when(repository.findById(1L)).thenReturn(Optional.of(leave(1L, DemandeEtat.EN_ATTENTE)));
        LeaveDecisionRequest no = new LeaveDecisionRequest();
        no.setApproved(false);
        no.setMotifRefus("non");
        service.decide(1L, no, 5L, false);
        verifyNoInteractions(payrollGuard);
    }

    @Test
    void selfServiceCreate_isNotGuarded() {
        when(jdbcTemplate.queryForList(anyString(), eq(Long.class), any())).thenReturn(List.of(PAYS));
        when(repository.countOverlapping(any(), any(), any(), any())).thenReturn(1L); // stop early
        LocalDate future = LocalDate.now().plusDays(30);
        assertThatThrownBy(() -> service.create(dto(future, future.plusDays(1)), 101L))
                .isInstanceOf(AppException.class)
                .satisfies(e -> assertThat(((AppException) e).getErrorCode()).isEqualTo(ErrorCode.LEAVE_OVERLAP));
        verifyNoInteractions(payrollGuard);
    }

    @Test
    void regularisation_isGuarded_withEmployeePays() {
        when(jdbcTemplate.queryForList(anyString(), eq(Long.class), any())).thenReturn(List.of(PAYS));
        doThrow(locked()).when(payrollGuard).requireOpen(PAYS, D1, D2);
        assertThatThrownBy(() -> service.createForEmployee(dto(D1, D2), 101L, 9L))
                .isInstanceOf(AppException.class).hasMessageContaining("clôturée");
        verify(repository, never()).save(any());
    }

    @Test
    void updateOfValide_guardsOldAndNewDates() {
        when(repository.findById(1L)).thenReturn(Optional.of(leave(1L, DemandeEtat.VALIDE)));
        LocalDate n1 = LocalDate.of(2026, 12, 1), n2 = LocalDate.of(2026, 12, 2);
        doThrow(locked()).when(payrollGuard).requireOpen(PAYS, n1, n2);
        assertThatThrownBy(() -> service.update(1L, dto(n1, n2), 9L, true))
                .isInstanceOf(AppException.class);
        verify(payrollGuard).requireOpen(PAYS, D1, D2);
        verify(payrollGuard).requireOpen(PAYS, n1, n2);
        verify(jdbcTemplate, never()).update(anyString(), any(Object[].class));
        verify(repository, never()).save(any());
    }

    @Test
    void updateOfPending_byOwner_isNotGuarded() {
        when(repository.findById(1L)).thenReturn(Optional.of(leave(1L, DemandeEtat.EN_ATTENTE)));
        when(repository.countOverlapping(any(), any(), any(), any())).thenReturn(1L); // stop early
        assertThatThrownBy(() -> service.update(1L, dto(D1, D2), 101L, false)).isInstanceOf(AppException.class);
        verifyNoInteractions(payrollGuard);
    }

    @Test
    void updateOfPending_bySettler_isNotGuarded() {
        when(repository.findById(1L)).thenReturn(Optional.of(leave(1L, DemandeEtat.EN_ATTENTE)));
        when(repository.countOverlapping(any(), any(), any(), any())).thenReturn(1L); // stop early
        assertThatThrownBy(() -> service.update(1L, dto(D1, D2), 9L, true)).isInstanceOf(AppException.class);
        verifyNoInteractions(payrollGuard);
    }

    @Test
    void legacyRowWithNullPays_isGuardedWithEmployeePays() {
        LeaveRequest l = leave(1L, DemandeEtat.EN_ATTENTE);
        l.setPaysId(null);
        when(repository.findById(1L)).thenReturn(Optional.of(l));
        service.decide(1L, approve(), 5L, false);
        verify(payrollGuard).requireOpen(PAYS, D1, D2);
    }

    @Test
    void bulkApprove_opensAndClosesTheGuardBatch() {
        when(absenceTypes.findCodesHiddenFromManagers()).thenReturn(List.of());
        when(repository.findPendingIdsForManager(any(), any(), any(), any(), anyInt(), any(), any(), any(), any()))
                .thenReturn(List.of(1L, 2L, 3L));
        for (long i = 1; i <= 3; i++) when(repository.findById(i)).thenReturn(Optional.of(leave(i, DemandeEtat.EN_ATTENTE)));
        BulkApproveResultDto r = service.bulkApprove(5L, null, null, null, null, null, null, false);
        assertThat(r.approved()).isEqualTo(3);
        var order = inOrder(payrollGuard);
        order.verify(payrollGuard).beginBatch();
        order.verify(payrollGuard, times(3)).requireOpen(PAYS, D1, D2);
        order.verify(payrollGuard).endBatch();
    }

    @Test
    void archiveOfValide_isGuarded_beforeRefund() {
        when(repository.findById(1L)).thenReturn(Optional.of(leave(1L, DemandeEtat.VALIDE)));
        doThrow(locked()).when(payrollGuard).requireOpen(PAYS, D1, D2);
        assertThatThrownBy(() -> service.archive(1L, 9L, "x")).isInstanceOf(AppException.class);
        verify(jdbcTemplate, never()).update(anyString(), any(Object[].class));
        verify(repository, never()).save(any());
    }

    @Test
    void archiveOfPending_isNotGuarded() {
        when(repository.findById(1L)).thenReturn(Optional.of(leave(1L, DemandeEtat.EN_ATTENTE)));
        service.archive(1L, 9L, "x");
        verifyNoInteractions(payrollGuard);
    }

    @Test
    void applyModification_guardsOldAndNewDates() {
        when(repository.findById(1L)).thenReturn(Optional.of(leave(1L, DemandeEtat.VALIDE)));
        LocalDate n1 = LocalDate.of(2026, 12, 1), n2 = LocalDate.of(2026, 12, 4);
        doThrow(locked()).when(payrollGuard).requireOpen(PAYS, D1, D2);
        assertThatThrownBy(() -> service.applyModification(1L, n1, n2, new BigDecimal("4"), 9L))
                .isInstanceOf(AppException.class);
        verify(jdbcTemplate, never()).update(anyString(), any(Object[].class));

        reset(payrollGuard);
        service.applyModification(1L, n1, n2, new BigDecimal("4"), 9L);
        verify(payrollGuard).requireOpen(PAYS, D1, D2);
        verify(payrollGuard).requireOpen(PAYS, n1, n2);
    }

    @Test
    void bulkApprove_skipsLockedRequests_andApprovesTheRest() {
        when(absenceTypes.findCodesHiddenFromManagers()).thenReturn(List.of());
        when(repository.findPendingIdsForManager(any(), any(), any(), any(), anyInt(), any(), any(), any(), any()))
                .thenReturn(List.of(1L, 2L, 3L));
        LeaveRequest l1 = leave(1L, DemandeEtat.EN_ATTENTE);
        LeaveRequest l2 = leave(2L, DemandeEtat.EN_ATTENTE);
        l2.setDateDebut(LocalDate.of(2026, 10, 1));
        l2.setDateFin(LocalDate.of(2026, 10, 2));
        LeaveRequest l3 = leave(3L, DemandeEtat.VALIDE); // already decided → ordinary failure
        when(repository.findById(1L)).thenReturn(Optional.of(l1));
        when(repository.findById(2L)).thenReturn(Optional.of(l2));
        when(repository.findById(3L)).thenReturn(Optional.of(l3));
        doThrow(locked()).when(payrollGuard).requireOpen(PAYS, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 2));

        BulkApproveResultDto r = service.bulkApprove(5L, null, null, null, null, null, null, false);

        assertThat(r.approved()).isEqualTo(1);
        assertThat(r.failed()).isEqualTo(1);
        assertThat(r.failures()).extracting(BulkApproveResultDto.Failure::leaveRequestId).containsExactly(3L);
        assertThat(r.skipped()).isEqualTo(1);
        assertThat(r.skippedItems()).hasSize(1);
        assertThat(r.skippedItems().get(0).leaveRequestId()).isEqualTo(2L);
        assertThat(r.skippedItems().get(0).reason()).contains("clôturée");
        assertThat(l1.getEtatDemande()).isEqualTo(DemandeEtat.VALIDE);
        assertThat(l2.getEtatDemande()).isEqualTo(DemandeEtat.EN_ATTENTE);
    }

    @Test
    void bulkResult_legacyConstructor_hasNoSkipped() {
        BulkApproveResultDto r = new BulkApproveResultDto(2, 0, List.of());
        assertThat(r.skipped()).isZero();
        assertThat(r.skippedItems()).isEmpty();
    }
}
