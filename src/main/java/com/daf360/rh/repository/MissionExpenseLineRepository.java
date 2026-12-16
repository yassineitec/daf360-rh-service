package com.daf360.rh.repository;

import com.daf360.rh.domain.MissionExpenseLine;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;

public interface MissionExpenseLineRepository extends JpaRepository<MissionExpenseLine, Long> {

    List<MissionExpenseLine> findByMissionIdOrderByExpenseDateAscIdAsc(Long missionId);

    boolean existsByMissionId(Long missionId);

    /** One mission total. */
    interface MissionTotal {
        Long getMissionId();
        BigDecimal getTotal();
    }

    /**
     * Totals for the list screens, aggregated in SQL. The caller chunks {@code missionIds}
     * (SQL Server: 2 100 parameters per statement) — see MissionLookups.
     */
    @Query("""
            SELECT l.missionId AS missionId, SUM(l.amount) AS total
            FROM MissionExpenseLine l
            WHERE l.missionId IN :missionIds
            GROUP BY l.missionId
            """)
    List<MissionTotal> sumAmountByMissionIds(@Param("missionIds") Collection<Long> missionIds);
}
