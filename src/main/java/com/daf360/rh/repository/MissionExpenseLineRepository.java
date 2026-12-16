package com.daf360.rh.repository;

import com.daf360.rh.domain.MissionExpenseLine;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface MissionExpenseLineRepository extends JpaRepository<MissionExpenseLine, Long> {

    List<MissionExpenseLine> findByMissionIdOrderByExpenseDateAscIdAsc(Long missionId);

    /** Batch read for the list screens (totals). */
    List<MissionExpenseLine> findByMissionIdIn(Collection<Long> missionIds);
}
