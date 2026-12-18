package com.daf360.rh.internship;

import com.daf360.rh.service.InternMeetingService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.*;

class InternMeetingReminderJobTest {
    InternMeetingService meetings = mock(InternMeetingService.class);
    InternMeetingReminderJob job = new InternMeetingReminderJob(meetings);

    @Test void oneFailingReminder_doesNotStopTheOthers() {
        when(meetings.reminderCandidates()).thenReturn(List.of(1L, 2L, 3L));
        when(meetings.remind(1L)).thenReturn(true);
        when(meetings.remind(2L)).thenThrow(new RuntimeException("boom"));
        when(meetings.remind(3L)).thenReturn(false);
        job.run();
        verify(meetings).markDone();
        verify(meetings).remind(1L);
        verify(meetings).remind(2L);
        verify(meetings).remind(3L);
    }

    @Test void failure_isNeverPropagated() {
        when(meetings.markDone()).thenThrow(new RuntimeException("db down"));
        assertThatCode(job::run).doesNotThrowAnyException();
        verify(meetings, never()).remind(anyLong());
    }
}
