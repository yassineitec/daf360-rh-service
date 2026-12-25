package com.daf360.rh.payrolllock;

import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.payrolllock.PayrollPeriodLockClient.LockCheck;
import com.daf360.rh.payrolllock.PayrollPeriodLockClient.MonthLock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PayrollInputGuardTest {

    private static final LocalDate FROM = LocalDate.of(2026, 11, 3);
    private static final LocalDate TO = LocalDate.of(2026, 11, 5);

    private final PayrollPeriodLockClient client = mock(PayrollPeriodLockClient.class);
    private final PayrollInputGuard guard = new PayrollInputGuard(client);

    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    private static void actor(String... authorities) {
        var auth = new UsernamePasswordAuthenticationToken("u", null,
                java.util.Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList());
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private static LockCheck locked(String lock, String message) {
        MonthLock m = new MonthLock(2026, 11, lock, "2026-11-25", "CLOSED".equals(lock));
        return new LockCheck(1L, List.of(m), true, m, message);
    }

    @Test
    void closed_isRefused_evenWithBypass() {
        actor("PAYROLL_BYPASS_INPUT_DEADLINE");
        when(client.check(1L, FROM, TO)).thenReturn(Optional.of(locked("CLOSED", "clôturée msg")));
        assertThatThrownBy(() -> guard.requireOpen(1L, FROM, TO))
                .isInstanceOf(AppException.class)
                .hasMessage("clôturée msg")
                .satisfies(e -> assertThat(((AppException) e).getErrorCode()).isEqualTo(ErrorCode.PAYROLL_INPUT_LOCKED));
        assertThat(ErrorCode.PAYROLL_INPUT_LOCKED.getStatus().value()).isEqualTo(409);
    }

    @Test
    void deadlinePassed_isRefused_withoutBypass() {
        actor("RESPONSE_LEAVE");
        when(client.check(1L, FROM, TO)).thenReturn(Optional.of(locked("DEADLINE_PASSED", "deadline msg")));
        assertThatThrownBy(() -> guard.requireOpen(1L, FROM, TO))
                .isInstanceOf(AppException.class).hasMessage("deadline msg");
    }

    @Test
    void deadlinePassed_isAllowed_forPayrollSuperAdmin() {
        actor("PAYROLL_SUPER_ADMIN");
        when(client.check(1L, FROM, TO)).thenReturn(Optional.of(locked("DEADLINE_PASSED", "deadline msg")));
        assertThatCode(() -> guard.requireOpen(1L, FROM, TO)).doesNotThrowAnyException();
    }

    @Test
    void closed_isRefused_forPayrollSuperAdmin() {
        actor("PAYROLL_SUPER_ADMIN");
        when(client.check(1L, FROM, TO)).thenReturn(Optional.of(locked("CLOSED", "clôturée msg")));
        assertThatThrownBy(() -> guard.requireOpen(1L, FROM, TO)).isInstanceOf(AppException.class);
    }

    @Test
    void deadlinePassed_isAllowed_withBypass() {
        actor("PAYROLL_BYPASS_INPUT_DEADLINE");
        when(client.check(1L, FROM, TO)).thenReturn(Optional.of(locked("DEADLINE_PASSED", "deadline msg")));
        assertThatCode(() -> guard.requireOpen(1L, FROM, TO)).doesNotThrowAnyException();
    }

    @Test
    void deadlinePassed_noAuthentication_isRefused() {
        when(client.check(1L, FROM, TO)).thenReturn(Optional.of(locked("DEADLINE_PASSED", "deadline msg")));
        assertThatThrownBy(() -> guard.requireOpen(1L, FROM, TO)).isInstanceOf(AppException.class);
    }

    @Test
    void failOpen_whenClientReturnsEmpty() {
        when(client.check(1L, FROM, TO)).thenReturn(Optional.empty());
        assertThatCode(() -> guard.requireOpen(1L, FROM, TO)).doesNotThrowAnyException();
    }

    @Test
    void notLocked_isAllowed() {
        when(client.check(1L, FROM, TO)).thenReturn(Optional.of(new LockCheck(1L, List.of(), false, null, null)));
        assertThatCode(() -> guard.requireOpen(1L, FROM, TO)).doesNotThrowAnyException();
    }

    @Test
    void missingMessage_fallsBackToFrenchText() {
        when(client.check(1L, FROM, TO)).thenReturn(Optional.of(locked("CLOSED", null)));
        assertThatThrownBy(() -> guard.requireOpen(1L, FROM, TO))
                .hasMessage("Saisie verrouillée : la paie de 11/2026 est clôturée — demandez sa réouverture.");
        when(client.check(1L, FROM, TO)).thenReturn(Optional.of(locked("DEADLINE_PASSED", " ")));
        assertThatThrownBy(() -> guard.requireOpen(1L, FROM, TO))
                .hasMessage("Saisie verrouillée pour la paie de 11/2026 : date limite du 25/11/2026 dépassée.");
    }

    @Test
    void nullPaysOrDate_isNotChecked() {
        assertThatCode(() -> guard.requireOpen(null, FROM, TO)).doesNotThrowAnyException();
        assertThatCode(() -> guard.requireOpen(1L, null, TO)).doesNotThrowAnyException();
        verify(client, never()).check(any(), any(), any());
    }

    @Test
    void nullTo_usesFrom() {
        when(client.check(1L, FROM, FROM)).thenReturn(Optional.empty());
        guard.requireOpen(1L, FROM, null);
        verify(client).check(1L, FROM, FROM);
    }

    @Test
    void violation_returnsMessageInsteadOfThrowing() {
        when(client.check(1L, FROM, TO)).thenReturn(Optional.of(locked("CLOSED", "m")));
        assertThat(guard.violation(1L, FROM, TO)).contains("m");
    }

    @Test
    void batch_sameRange_callsPayrollOnce() {
        actor("RESPONSE_LEAVE");
        when(client.check(1L, FROM, TO)).thenReturn(Optional.of(new LockCheck(1L, List.of(), false, null, null)));
        guard.beginBatch();
        try {
            guard.requireOpen(1L, FROM, TO);
            guard.requireOpen(1L, FROM, TO);
            guard.requireOpen(1L, FROM, TO);
        } finally { guard.endBatch(); }
        verify(client, times(1)).check(1L, FROM, TO);
        // outside the batch: no memo any more
        guard.requireOpen(1L, FROM, TO);
        verify(client, times(2)).check(1L, FROM, TO);
    }

    @Test
    void batch_afterAFailure_noFurtherCalls_failOpen() {
        when(client.check(any(), any(), any())).thenReturn(Optional.empty());
        guard.beginBatch();
        try {
            assertThatCode(() -> {
                guard.requireOpen(1L, FROM, TO);
                guard.requireOpen(1L, FROM, TO);
                guard.requireOpen(1L, FROM.plusDays(10), TO.plusDays(10));
            }).doesNotThrowAnyException();
        } finally { guard.endBatch(); }
        verify(client, times(1)).check(any(), any(), any());
    }

    @Test
    void batch_cachedLock_stillRespectsBypassPerActor() {
        when(client.check(1L, FROM, TO)).thenReturn(Optional.of(locked("DEADLINE_PASSED", "m")));
        guard.beginBatch();
        try {
            actor("RESPONSE_LEAVE");
            assertThatThrownBy(() -> guard.requireOpen(1L, FROM, TO)).isInstanceOf(AppException.class);
            actor("PAYROLL_BYPASS_INPUT_DEADLINE");
            assertThatCode(() -> guard.requireOpen(1L, FROM, TO)).doesNotThrowAnyException();
        } finally { guard.endBatch(); }
        verify(client, times(1)).check(1L, FROM, TO);
    }
}
