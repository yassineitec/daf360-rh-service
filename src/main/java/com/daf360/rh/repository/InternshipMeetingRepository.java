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

    /**
     * Candidats aux relances : terminées avant {@code cutoff} (= maintenant − 1 h), sans retour, non annulées, stage non
     * annulé, dossier non archivé. Le « une par jour à partir de 9 h » est décidé en Java (MeetingRules.reminderDue).
     */
    @Query(value = """
            SELECT m.id FROM dbo.internship_meetings m
            JOIN dbo.internships s ON s.id = m.internship_id
            JOIN dbo.interns i ON i.id = s.intern_id
            WHERE m.feedback_at IS NULL AND m.status <> 'CANCELLED' AND m.end_at <= :cutoff
              AND i.archived = 0 AND (s.manual_status IS NULL OR s.manual_status <> 'CANCELLED')
            ORDER BY m.end_at, m.id
            """, nativeQuery = true)
    List<Long> reminderCandidates(@Param("cutoff") OffsetDateTime cutoff);
}
