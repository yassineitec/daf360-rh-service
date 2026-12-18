package com.daf360.rh.repository;

import com.daf360.rh.domain.InternshipMeeting;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

public interface InternshipMeetingRepository extends JpaRepository<InternshipMeeting, Long> {

    /** Réunions d'un stage dans l'ordre chronologique (annulées comprises). */
    List<InternshipMeeting> findByInternshipIdOrderByStartAtAscIdAsc(Long internshipId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM InternshipMeeting m WHERE m.id = :id")
    Optional<InternshipMeeting> findByIdForUpdate(@Param("id") Long id);

    /** Le stage d'une réunion, sans la charger (ordre de verrouillage : stagiaire, stage, réunion). */
    @Query("SELECT m.internshipId FROM InternshipMeeting m WHERE m.id = :id")
    Optional<Long> findInternshipIdById(@Param("id") Long id);

    @Query("SELECT COALESCE(MAX(m.seq), 0) FROM InternshipMeeting m WHERE m.internshipId = :internshipId")
    int maxSeq(@Param("internshipId") Long internshipId);

    /** Job : la fin est passée → DONE (le retour, lui, pose DONE immédiatement). */
    @Modifying
    @Query(value = "UPDATE dbo.internship_meetings SET status = 'DONE', updated_at = :now "
            + "WHERE status IN ('PLANNED','POSTPONED') AND end_at <= :now", nativeQuery = true)
    int markDone(@Param("now") OffsetDateTime now);
}
