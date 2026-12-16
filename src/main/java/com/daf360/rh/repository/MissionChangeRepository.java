package com.daf360.rh.repository;

import com.daf360.rh.domain.MissionChange;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface MissionChangeRepository extends JpaRepository<MissionChange, Long> {

    List<MissionChange> findByMissionIdOrderByCreatedAtAscIdAsc(Long missionId);
}
