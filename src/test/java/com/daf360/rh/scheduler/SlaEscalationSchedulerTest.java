package com.daf360.rh.scheduler;

import com.daf360.rh.domain.EmployeeRequest;
import com.daf360.rh.domain.RequestTypeCatalog;
import com.daf360.rh.domain.enums.RequestStatus;
import com.daf360.rh.notification.NotificationRoutingService;
import com.daf360.rh.notification.RoutingContext;
import com.daf360.rh.repository.EmployeeRequestRepository;
import com.daf360.rh.repository.RequestTypeCatalogRepository;
import com.daf360.rh.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** A late request is reported once, to whoever can move it forward. */
@ExtendWith(MockitoExtension.class)
class SlaEscalationSchedulerTest {

    @Mock EmployeeRequestRepository    requestRepo;
    @Mock RequestTypeCatalogRepository typeRepo;
    @Mock NotificationService          mails;
    @Mock NotificationRoutingService   routing;
    @Mock JdbcTemplate                 jdbc;

    private SlaEscalationScheduler scheduler;

    @BeforeEach
    void setUp() {
        scheduler = new SlaEscalationScheduler(requestRepo, typeRepo, mails, routing, jdbc);
        when(typeRepo.findAllById(any())).thenReturn(List.of(RequestTypeCatalog.builder()
                .id(10L).displayNameFr("Adresse").defaultSlaDays(2).build()));   // late after 3 days
    }

    private void open(RequestStatus status, int days) {
        when(requestRepo.findOverduePastThreshold(any(), any())).thenReturn(List.of(EmployeeRequest.builder()
                .id(42L).employeeProfileId(1L).requestTypeId(10L).paysId(1L).status(status)
                .submissionDate(OffsetDateTime.now().minusDays(days)).build()));
    }

    private void claim(int rows) { when(jdbc.update(contains("SYSDATETIMEOFFSET"), eq(42L))).thenReturn(rows); }

    private void dispatch(boolean failed) {
        when(routing.dispatchNow(any())).thenReturn(new NotificationRoutingService.DispatchResult(!failed, 1, 0, failed));
    }

    @Test
    void late_isReportedToTheDesk() {
        open(RequestStatus.SUBMITTED, 5); claim(1); dispatch(false);
        scheduler.runEscalations();

        ArgumentCaptor<RoutingContext> c = ArgumentCaptor.forClass(RoutingContext.class);
        verify(routing).dispatchNow(c.capture());
        assertThat(c.getValue().getEventCode()).isEqualTo("REQUEST_OVERDUE");
        assertThat(c.getValue().getDynamicPermission()).isNull();
        assertThat(c.getValue().getTemplateVars()).containsEntry("days", "5").containsEntry("sla", "2");
        verify(mails).sendToHrManager(any(), any());
    }

    @Test
    void waitingForTheSecondApproval_isReportedToThoseWhoGiveIt() {
        open(RequestStatus.PENDING_L2, 5); claim(1); dispatch(false);
        scheduler.runEscalations();
        verify(routing).dispatchNow(argThat(c -> "RH_APPROVE_SENSITIVE_REQUESTS".equals(c.getDynamicPermission())));
    }

    @Test
    void alreadyReported_orStillOnTime_isSilent() {
        open(RequestStatus.SUBMITTED, 5); claim(0);
        scheduler.runEscalations();
        open(RequestStatus.SUBMITTED, 2);
        scheduler.runEscalations();
        verifyNoInteractions(routing, mails);
    }

    @Test
    void failedSending_isTriedAgainLater() {
        open(RequestStatus.SUBMITTED, 5); claim(1); dispatch(true);
        scheduler.runEscalations();
        verify(jdbc).update(contains("overdue_notified_at = NULL"), eq(42L));
        verifyNoInteractions(mails);
    }
}
