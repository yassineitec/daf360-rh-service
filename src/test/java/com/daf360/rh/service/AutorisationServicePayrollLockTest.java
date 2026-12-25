package com.daf360.rh.service;

import com.daf360.rh.domain.Autorisation;
import com.daf360.rh.domain.enums.DemandeEtat;
import com.daf360.rh.dto.autorisation.AutorisationCreate;
import com.daf360.rh.dto.autorisation.AutorisationDecision;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.history.RequestHistoryRecorder;
import com.daf360.rh.notification.NotificationRoutingService;
import com.daf360.rh.payrolllock.PayrollInputGuard;
import com.daf360.rh.repository.AutorisationRepository;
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

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Payroll-lock guards on the autorisation write paths (payroll closure step 2, spec §1.4). */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AutorisationServicePayrollLockTest {

    private static final Long PAYS = 7L;
    private static final LocalDate DAY = LocalDate.of(2026, 11, 10);

    @Mock AutorisationRepository repository;
    @Mock RequestHistoryRecorder historyRecorder;
    @Mock LeaveApproverService approvers;
    @Mock TenantService tenantService;
    @Mock JdbcTemplate jdbcTemplate;
    @Mock NotificationRoutingService routing;
    @Mock LeaveAccessGuard access;
    @Mock PayrollInputGuard payrollGuard;

    @InjectMocks AutorisationService service;

    @BeforeEach
    void setUp() {
        when(access.paysOf(any(), any())).thenAnswer(i -> i.getArgument(0) != null ? i.getArgument(0) : PAYS);
        when(approvers.canDecide(any(), any(), any())).thenReturn(true);
        when(repository.save(any(Autorisation.class))).thenAnswer(i -> i.getArgument(0));
        when(jdbcTemplate.queryForList(anyString(), eq(Long.class), any())).thenReturn(List.of(PAYS));
    }

    private static AppException locked() {
        return new AppException(ErrorCode.PAYROLL_INPUT_LOCKED, "verrouillé");
    }

    private Autorisation aut(DemandeEtat etat) {
        return Autorisation.builder().id(1L).collaborateurId(101L).responsableId(5L).paysId(PAYS)
                .dateAutorisation(DAY).startTime(LocalTime.of(9, 0)).endTime(LocalTime.of(10, 0))
                .dureeMinutes(60).etatDemande(etat).build();
    }

    private static AutorisationCreate dto(LocalDate day) {
        AutorisationCreate d = new AutorisationCreate();
        d.setDateAutorisation(day);
        d.setStartTime(LocalTime.of(9, 0));
        d.setEndTime(LocalTime.of(10, 0));
        d.setResponsableId(5L);
        return d;
    }

    @Test
    void settle_isGuarded_withEmployeePays() {
        doThrow(locked()).when(payrollGuard).requireOpen(PAYS, DAY, DAY);
        assertThatThrownBy(() -> service.settle(dto(DAY), 101L, 9L)).isInstanceOf(AppException.class);
        verify(repository, never()).save(any());
    }

    @Test
    void selfServiceCreate_isNotGuarded() {
        service.create(dto(LocalDate.now().plusDays(10)), 101L);
        verifyNoInteractions(payrollGuard);
        verify(repository).save(any());
    }

    @Test
    void approve_isGuarded() {
        when(repository.findById(1L)).thenReturn(Optional.of(aut(DemandeEtat.EN_ATTENTE)));
        doThrow(locked()).when(payrollGuard).requireOpen(PAYS, DAY, DAY);
        AutorisationDecision d = new AutorisationDecision();
        d.setApproved(true);
        assertThatThrownBy(() -> service.decide(1L, d, 5L, false)).isInstanceOf(AppException.class);
        verify(repository, never()).save(any());
    }

    @Test
    void refuse_isNotGuarded() {
        when(repository.findById(1L)).thenReturn(Optional.of(aut(DemandeEtat.EN_ATTENTE)));
        AutorisationDecision d = new AutorisationDecision();
        d.setApproved(false);
        d.setMotifRefus("non");
        assertThat(service.decide(1L, d, 5L, false).getEtatDemande()).isEqualTo(DemandeEtat.REFUSE);
        verifyNoInteractions(payrollGuard);
    }

    @Test
    void updateOfValide_guardsOldAndNewDay() {
        when(repository.findById(1L)).thenReturn(Optional.of(aut(DemandeEtat.VALIDE)));
        LocalDate newDay = LocalDate.of(2026, 12, 3);
        doThrow(locked()).when(payrollGuard).requireOpen(PAYS, newDay, newDay);
        assertThatThrownBy(() -> service.update(1L, dto(newDay), 9L, true)).isInstanceOf(AppException.class);
        verify(payrollGuard).requireOpen(PAYS, DAY, DAY);
        verify(repository, never()).save(any());
    }

    @Test
    void updateOfPending_bySettler_isNotGuarded() {
        when(repository.findById(1L)).thenReturn(Optional.of(aut(DemandeEtat.EN_ATTENTE)));
        service.update(1L, dto(DAY.plusDays(1)), 9L, true);
        verifyNoInteractions(payrollGuard);
    }

    @Test
    void legacyRowWithNullPays_isGuardedWithEmployeePays() {
        Autorisation a = aut(DemandeEtat.VALIDE);
        a.setPaysId(null);
        when(repository.findById(1L)).thenReturn(Optional.of(a));
        service.archive(1L, 9L);
        verify(payrollGuard).requireOpen(PAYS, DAY, DAY);
    }

    @Test
    void updateOfPending_byOwner_isNotGuarded() {
        when(repository.findById(1L)).thenReturn(Optional.of(aut(DemandeEtat.EN_ATTENTE)));
        service.update(1L, dto(DAY.plusDays(1)), 101L, false);
        verifyNoInteractions(payrollGuard);
    }

    @Test
    void archiveOfValide_isGuarded() {
        when(repository.findById(1L)).thenReturn(Optional.of(aut(DemandeEtat.VALIDE)));
        doThrow(locked()).when(payrollGuard).requireOpen(PAYS, DAY, DAY);
        assertThatThrownBy(() -> service.archive(1L, 9L)).isInstanceOf(AppException.class);
        verify(repository, never()).save(any());
    }

    @Test
    void archiveOfPending_isNotGuarded() {
        when(repository.findById(1L)).thenReturn(Optional.of(aut(DemandeEtat.EN_ATTENTE)));
        service.archive(1L, 9L);
        verifyNoInteractions(payrollGuard);
    }

    @Test
    void withdrawOfPending_isNotGuarded() {
        when(repository.findById(1L)).thenReturn(Optional.of(aut(DemandeEtat.EN_ATTENTE)));
        service.withdraw(1L, "erreur", 101L);
        verifyNoInteractions(payrollGuard);
    }
}
