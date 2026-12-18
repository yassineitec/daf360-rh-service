package com.daf360.rh.internship;

import com.daf360.rh.service.calendar.GraphCalendarService;
import com.daf360.rh.service.calendar.GraphCalendarService.CreatedEvent;
import com.daf360.rh.service.calendar.GraphCalendarService.UpdateOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MeetingSyncTest {
    static final OffsetDateTime START = OffsetDateTime.parse("2027-01-04T09:00:00Z");
    static final String SUBJECT = "Suivi de stage n° 2 — Sami Ben Ali (ST-TN-2026-001)";

    GraphCalendarService graph = mock(GraphCalendarService.class);
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
    MeetingSync sync = new MeetingSync(graph, jdbc, txManager);

    static MeetingSync.Row row(boolean isFinal, String status, String eventId, String graphOrganizer, String organizerEmail) {
        return new MeetingSync.Row(5L, 2, START, START.plusHours(1), isFinal, status, eventId, graphOrganizer,
                "ST-TN-2026-001", "Sami Ben Ali", organizerEmail, "enc@arx.ing");
    }

    @SuppressWarnings("unchecked")
    void loads(MeetingSync.Row row) {
        when(jdbc.query(eq(MeetingSync.LOAD_SQL), any(RowMapper.class), eq(5L))).thenReturn(List.of(row));
    }

    @BeforeEach void configured() { when(graph.isConfigured()).thenReturn(true); }

    @Test void notConfigured_marksDisabled_withoutCallingGraph() {
        when(graph.isConfigured()).thenReturn(false);
        loads(row(false, "PLANNED", null, null, "rh@arx.ing"));
        sync.push(5L);
        verify(jdbc).update(MeetingSync.STATUS_SQL, "DISABLED", null, 5L);
        verify(graph, never()).createEvent(any(), any(), any(), any(), any(), any());
    }

    @Test void create_success_storesEventJoinUrlAndOrganizer() {
        loads(row(false, "PLANNED", null, null, "rh@arx.ing"));
        when(graph.createEvent("rh@arx.ing", SUBJECT, START, START.plusHours(1), List.of("enc@arx.ing"), null))
                .thenReturn(Optional.of(new CreatedEvent("ev1", "https://teams/x")));
        sync.push(5L);
        verify(jdbc).update(MeetingSync.EVENT_SQL, "ev1", "rh@arx.ing", "https://teams/x", 5L);
    }

    @Test void create_failure_marksFailed() {
        loads(row(false, "PLANNED", null, null, "rh@arx.ing"));
        when(graph.createEvent(any(), any(), any(), any(), any(), any())).thenReturn(Optional.empty());
        sync.push(5L);
        verify(jdbc).update(MeetingSync.STATUS_SQL, "FAILED", MeetingSync.CREATE_FAILED, 5L);
    }

    @Test void organizerWithoutEmail_marksFailed() {
        loads(row(false, "PLANNED", null, null, null));
        sync.push(5L);
        verify(jdbc).update(MeetingSync.STATUS_SQL, "FAILED", MeetingSync.NO_ORGANIZER_EMAIL, 5L);
        verify(graph, never()).createEvent(any(), any(), any(), any(), any(), any());
    }

    @Test void existingEvent_isUpdated() {
        loads(row(false, "POSTPONED", "ev1", "old-rh@arx.ing", "rh@arx.ing"));
        when(graph.updateEvent("old-rh@arx.ing", "ev1", SUBJECT, START, START.plusHours(1), List.of("enc@arx.ing"), null))
                .thenReturn(UpdateOutcome.SUCCESS);
        sync.push(5L);
        verify(jdbc).update(MeetingSync.STATUS_SQL, "OK", null, 5L);
        verify(graph, never()).createEvent(any(), any(), any(), any(), any(), any());
    }

    @Test void deletedInOutlook_isRecreated() {
        loads(row(false, "PLANNED", "ev1", "rh@arx.ing", "rh@arx.ing"));
        when(graph.updateEvent(any(), any(), any(), any(), any(), any(), any())).thenReturn(UpdateOutcome.EVENT_NOT_FOUND);
        when(graph.createEvent("rh@arx.ing", SUBJECT, START, START.plusHours(1), List.of("enc@arx.ing"), null))
                .thenReturn(Optional.of(new CreatedEvent("ev2", "https://teams/y")));
        sync.push(5L);
        verify(jdbc).update(MeetingSync.EVENT_SQL, "ev2", "rh@arx.ing", "https://teams/y", 5L);
    }

    @Test void ambiguousUpdateFailure_neverRecreates() {
        loads(row(false, "PLANNED", "ev1", "rh@arx.ing", "rh@arx.ing"));
        when(graph.updateEvent(any(), any(), any(), any(), any(), any(), any())).thenReturn(UpdateOutcome.FAILED);
        sync.push(5L);
        verify(jdbc).update(MeetingSync.STATUS_SQL, "FAILED", MeetingSync.UPDATE_FAILED, 5L);
        verify(graph, never()).createEvent(any(), any(), any(), any(), any(), any());
    }

    @Test void finalMeeting_subjectSaysClosing() {
        loads(row(true, "PLANNED", null, null, "rh@arx.ing"));
        when(graph.createEvent(any(), any(), any(), any(), any(), any())).thenReturn(Optional.empty());
        sync.push(5L);
        verify(graph).createEvent(eq("rh@arx.ing"), eq("Réunion de clôture de stage — Sami Ben Ali (ST-TN-2026-001)"),
                any(), any(), any(), any());
    }

    @Test void cancelledMeeting_isNotPushed() {
        loads(row(false, "CANCELLED", "ev1", "rh@arx.ing", "rh@arx.ing"));
        sync.push(5L);
        verifyNoMoreInteractions(graph);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test void pushAfterCommit_waitsForTheCommit() {
        loads(row(false, "PLANNED", null, null, "rh@arx.ing"));
        when(graph.createEvent(any(), any(), any(), any(), any(), any())).thenReturn(Optional.empty());
        TransactionSynchronizationManager.initSynchronization();
        try {
            sync.pushAfterCommit(List.of(5L));
            verify(graph, never()).createEvent(any(), any(), any(), any(), any(), any());
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
            verify(graph).createEvent(any(), any(), any(), any(), any(), any());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test void cancelAfterCommit_withoutTransaction_runsAtOnce() {
        sync.cancelAfterCommit(List.of(new MeetingSync.GraphRef("rh@arx.ing", "ev1")), "motif");
        verify(graph).cancelEvent("rh@arx.ing", "ev1", "motif");
    }

    @Test void load_locksTheMeetingRow_insideANewTransaction() {
        org.assertj.core.api.Assertions.assertThat(MeetingSync.LOAD_SQL).contains("internship_meetings m WITH (UPDLOCK, ROWLOCK)")
                .contains("dbo.internships s WITH (NOLOCK)").contains("dbo.Users sv WITH (NOLOCK)");
        loads(row(false, "PLANNED", null, null, "rh@arx.ing"));
        when(graph.createEvent(any(), any(), any(), any(), any(), any())).thenReturn(Optional.empty());
        sync.push(5L);
        org.mockito.InOrder order = inOrder(txManager, jdbc);
        order.verify(txManager).getTransaction(argThat(d -> d.getPropagationBehavior()
                == org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW));
        order.verify(jdbc).query(eq(MeetingSync.LOAD_SQL), any(RowMapper.class), eq(5L));
        order.verify(jdbc).update(MeetingSync.STATUS_SQL, "FAILED", MeetingSync.CREATE_FAILED, 5L);
        order.verify(txManager).commit(any());
    }

    @Test @SuppressWarnings("unchecked") void twoPushes_ofTheSameMeeting_createOnlyOneEvent() {
        // La 2e poussée attend le verrou de la 1re puis relit la ligne : l'identifiant d'événement y est.
        when(jdbc.query(eq(MeetingSync.LOAD_SQL), any(RowMapper.class), eq(5L)))
                .thenReturn(List.of(row(false, "PLANNED", null, null, "rh@arx.ing")))
                .thenReturn(List.of(row(false, "PLANNED", "ev1", "rh@arx.ing", "rh@arx.ing")));
        when(graph.createEvent(any(), any(), any(), any(), any(), any()))
                .thenReturn(Optional.of(new CreatedEvent("ev1", "https://teams/x")));
        when(graph.updateEvent(any(), any(), any(), any(), any(), any(), any())).thenReturn(UpdateOutcome.SUCCESS);
        sync.push(5L);
        sync.push(5L);
        verify(graph, times(1)).createEvent(any(), any(), any(), any(), any(), any());
        verify(graph, times(1)).updateEvent(eq("rh@arx.ing"), eq("ev1"), any(), any(), any(), any(), any());
    }

    @Test void unexpectedError_marksFailedInAFreshTransaction() {
        when(jdbc.query(eq(MeetingSync.LOAD_SQL), any(RowMapper.class), eq(5L))).thenThrow(new RuntimeException("deadlock"));
        sync.push(5L);
        verify(jdbc).update(MeetingSync.STATUS_SQL, "FAILED", MeetingSync.CREATE_FAILED, 5L);
        verify(txManager).rollback(any());
    }

    @Test void cancelAsync_oneFailureDoesNotStopTheOthers() {
        doThrow(new RuntimeException("x")).when(graph).cancelEvent("rh@arx.ing", "ev1", "m");
        sync.cancelAsync(List.of(new MeetingSync.GraphRef("rh@arx.ing", "ev1"), new MeetingSync.GraphRef("rh@arx.ing", "ev2")), "m");
        verify(graph).cancelEvent("rh@arx.ing", "ev2", "m");
    }

    @Test void asyncEntryPoints_areAnnotated() throws Exception {
        org.assertj.core.api.Assertions.assertThat(MeetingSync.class.getMethod("pushAsync", List.class)
                .isAnnotationPresent(org.springframework.scheduling.annotation.Async.class)).isTrue();
        org.assertj.core.api.Assertions.assertThat(MeetingSync.class.getMethod("cancelAsync", List.class, String.class)
                .isAnnotationPresent(org.springframework.scheduling.annotation.Async.class)).isTrue();
    }
}
