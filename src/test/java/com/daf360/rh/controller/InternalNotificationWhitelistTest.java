package com.daf360.rh.controller;

import com.daf360.rh.config.AppProperties;
import com.daf360.rh.notification.NotificationEntityType;
import com.daf360.rh.notification.NotificationRoutingService;
import com.daf360.rh.notification.RoutingContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/** POST /api/hr/internal/notifications — which event families another service may send. */
class InternalNotificationWhitelistTest {

    private final NotificationRoutingService routing = mock(NotificationRoutingService.class);
    private InternalSalaryAdvanceController controller;

    @BeforeEach
    void setUp() {
        AppProperties props = new AppProperties();
        props.setInternalApiKey("k");
        controller = new InternalSalaryAdvanceController(null, null, routing, null, props, null);
    }

    private static InternalSalaryAdvanceController.NotificationRequest req(String code, String entityType) {
        return new InternalSalaryAdvanceController.NotificationRequest(
                code, 178L, null, 42L, Map.of("month", "11/2026"), entityType, null, null);
    }

    private RoutingContext dispatched() {
        ArgumentCaptor<RoutingContext> ctx = ArgumentCaptor.forClass(RoutingContext.class);
        verify(routing).resolveAndDispatch(ctx.capture());
        return ctx.getValue();
    }

    @Test
    void payrollClosingReminder_isAccepted_asPayrollPeriod() {
        controller.notify(req("PAYROLL_CLOSING_REMINDER", null), "k");
        RoutingContext c = dispatched();
        assertThat(c.getEventCode()).isEqualTo("PAYROLL_CLOSING_REMINDER");
        assertThat(c.getEntityType()).isEqualTo(NotificationEntityType.PAYROLL_PERIOD);
        assertThat(c.getEntityId()).isEqualTo(42L);
        assertThat(c.getPaysId()).isEqualTo(178L);
    }

    @Test
    void payrollPeriodAutoClosed_isAccepted_andCannotChooseAnotherKind() {
        controller.notify(req("PAYROLL_PERIOD_AUTO_CLOSED", "CANDIDATE"), "k");
        assertThat(dispatched().getEntityType()).isEqualTo(NotificationEntityType.PAYROLL_PERIOD);
    }

    @Test
    void salaryAdvanceAndTimesheet_stillAccepted() {
        controller.notify(req("SALARY_ADVANCE_APPROVED", null), "k");
        controller.notify(req("TIMESHEET_REJECTED", "TIMESHEET_REJECTED"), "k");
        verify(routing, times(2)).resolveAndDispatch(any());
    }

    @Test
    void financeApprovals_areAccepted_withTheirOwnKindAndOnlyAReportingLink() {
        controller.notify(new InternalSalaryAdvanceController.NotificationRequest("FACT_BUDGET_SUBMITTED", 178L, 7L, 5L,
                Map.of(), "CANDIDATE", 7L, "/finance/reporting/budget?paysId=178&year=2026"), "k");
        RoutingContext c = dispatched();
        assertThat(c.getEntityType()).isEqualTo(NotificationEntityType.FINANCE_BUDGET);
        assertThat(c.getLink()).isEqualTo("/finance/reporting/budget?paysId=178&year=2026");
        assertThat(c.getActorUserId()).isEqualTo(7L);

        clearInvocations(routing);
        controller.notify(new InternalSalaryAdvanceController.NotificationRequest("FACT_PL_REPORT_ENDORSED", 178L, 7L, 9L,
                Map.of(), null, 8L, "https://example.com/x"), "k");
        c = dispatched();
        assertThat(c.getEntityType()).isEqualTo(NotificationEntityType.FINANCE_PL_REPORT);
        assertThat(c.getLink()).isNull();
    }

    @Test
    void otherFamilies_areRefused() {
        assertThatThrownBy(() -> controller.notify(req("LEAVE_DECIDED", null), "k"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
        assertThatThrownBy(() -> controller.notify(req("PAYROLL_RUN_DONE", null), "k"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
        assertThatThrownBy(() -> controller.notify(req(null, null), "k"))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(routing);
    }

    @Test
    void wrongKey_isRefused() {
        assertThatThrownBy(() -> controller.notify(req("PAYROLL_CLOSING_REMINDER", null), "bad"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("403");
        verifyNoInteractions(routing);
    }
}
