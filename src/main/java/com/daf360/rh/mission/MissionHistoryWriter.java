package com.daf360.rh.mission;

import com.daf360.rh.domain.Mission;
import com.daf360.rh.domain.MissionStatusHistory;
import com.daf360.rh.domain.enums.MissionExpenseStatus;
import com.daf360.rh.domain.enums.MissionStatus;
import com.daf360.rh.repository.MissionStatusHistoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Writes {@code mission_status_history}: kind MISSION (RH decision, postponement, completion)
 * or EXPENSES (draft, submission, finance decision — RG04, RG12). The reason goes in notes.
 */
@Component
@RequiredArgsConstructor
public class MissionHistoryWriter {

    public static final String KIND_MISSION  = "MISSION";
    public static final String KIND_EXPENSES = "EXPENSES";

    private final MissionStatusHistoryRepository historyRepo;

    public void mission(Mission m, MissionStatus from, MissionStatus to, Long actorId, String notes) {
        save(m, KIND_MISSION, from == null ? null : from.name(), to.name(), actorId, notes);
    }

    public void expenses(Mission m, MissionExpenseStatus from, MissionExpenseStatus to, Long actorId, String notes) {
        save(m, KIND_EXPENSES, from == null ? null : from.name(), to.name(), actorId, notes);
    }

    private void save(Mission m, String kind, String from, String to, Long actorId, String notes) {
        String n = notes != null && notes.length() > 1000 ? notes.substring(0, 999) + "…" : notes;
        historyRepo.save(MissionStatusHistory.builder().missionId(m.getId()).kind(kind)
                .fromStatus(from).toStatus(to).actorUserId(actorId).notes(n).build());
    }
}
