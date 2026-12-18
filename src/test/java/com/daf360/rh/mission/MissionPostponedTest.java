package com.daf360.rh.mission;

import com.daf360.rh.domain.Mission;
import com.daf360.rh.domain.enums.MissionStatus;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class MissionPostponedTest {

    private static Mission mission(MissionStatus status, OffsetDateTime decidedAt) {
        Mission m = new Mission();
        m.setStatus(status);
        m.setDecidedAt(decidedAt);
        return m;
    }

    @Test
    void pendingWithADecisionIsPostponed() {
        assertThat(MissionMapper.isPostponed(mission(MissionStatus.PENDING_VALIDATION, OffsetDateTime.now()))).isTrue();
    }

    @Test
    void newPendingValidatedOrRefusedIsNot() {
        assertThat(MissionMapper.isPostponed(mission(MissionStatus.PENDING_VALIDATION, null))).isFalse();
        assertThat(MissionMapper.isPostponed(mission(MissionStatus.VALIDATED, OffsetDateTime.now()))).isFalse();
        assertThat(MissionMapper.isPostponed(mission(MissionStatus.REFUSED, OffsetDateTime.now()))).isFalse();
    }
}
