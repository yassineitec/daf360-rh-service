package com.daf360.rh.internship;

import com.daf360.rh.service.InternMeetingService;
import com.daf360.rh.service.InternMeetingService.ReminderCandidate;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class InternMeetingReminderJobTest {
    InternMeetingService meetings = mock(InternMeetingService.class);
    InternMeetingReminderJob job = new InternMeetingReminderJob(meetings);

    static ReminderCandidate c(long id) { return new ReminderCandidate(id, 50L, 5L, false); }

    @Test void oneFailingReminder_doesNotStopTheOthers() {
        when(meetings.reminderCandidates()).thenReturn(List.of(c(1), c(2), c(3)));
        when(meetings.remind(c(1))).thenReturn(true);
        when(meetings.remind(c(2))).thenThrow(new RuntimeException("boom"));
        when(meetings.remind(c(3))).thenReturn(false);
        job.run();
        verify(meetings).markDone();
        verify(meetings).remind(c(1));
        verify(meetings).remind(c(2));
        verify(meetings).remind(c(3));
    }

    @Test void failure_isNeverPropagated() {
        when(meetings.markDone()).thenThrow(new RuntimeException("db down"));
        assertThatCode(job::run).doesNotThrowAnyException();
        verify(meetings, never()).remind(any());
    }
}
