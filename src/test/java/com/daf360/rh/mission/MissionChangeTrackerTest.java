package com.daf360.rh.mission;

import com.daf360.rh.domain.Mission;
import com.daf360.rh.domain.MissionChange;
import com.daf360.rh.domain.enums.MissionScope;
import com.daf360.rh.repository.MissionChangeRepository;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class MissionChangeTrackerTest {
    MissionChangeRepository repo = mock(MissionChangeRepository.class);
    MissionChangeTracker tracker = new MissionChangeTracker(repo);

    @Test @SuppressWarnings("unchecked")
    void recordsOneRowPerChangedField_withOldAndNewValue() {
        Mission before = Mission.builder().id(7L).title("Audit").city("Sfax").scope(MissionScope.NATIONAL)
                .startDate(LocalDate.of(2026, 12, 20)).endDate(LocalDate.of(2026, 12, 22)).build();
        MissionChangeTracker.Snapshot snap = tracker.snapshot(before);
        before.setCity("Sousse");
        before.setEndDate(LocalDate.of(2026, 12, 23));

        tracker.record(snap, before, 99L);

        ArgumentCaptor<List<MissionChange>> rows = ArgumentCaptor.forClass(List.class);
        verify(repo).saveAll(rows.capture());
        assertThat(rows.getValue()).extracting(MissionChange::getField, MissionChange::getOldValue, MissionChange::getNewValue)
                .containsExactlyInAnyOrder(
                        Tuple.tuple("city", "Sfax", "Sousse"),
                        Tuple.tuple("endDate", "2026-12-22", "2026-12-23"));
        assertThat(rows.getValue()).allMatch(c -> c.getActorUserId() == 99L && c.getMissionId() == 7L);
    }

    @Test
    void nothingChanged_nothingSaved() {
        Mission m = Mission.builder().id(7L).title("Audit").city("Sfax").build();
        tracker.record(tracker.snapshot(m), m, 1L);
        verify(repo, never()).saveAll(any());
    }

    @Test
    void blankAndNull_areTheSameValue() {
        Mission m = Mission.builder().id(7L).title("Audit").city("Sfax").details(null).build();
        MissionChangeTracker.Snapshot snap = tracker.snapshot(m);
        m.setDetails("   ");
        tracker.record(snap, m, 1L);
        verify(repo, never()).saveAll(any());
    }
}
