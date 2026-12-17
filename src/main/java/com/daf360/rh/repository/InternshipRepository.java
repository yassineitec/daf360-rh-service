package com.daf360.rh.repository;

import com.daf360.rh.domain.Internship;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface InternshipRepository extends JpaRepository<Internship, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM Internship s WHERE s.id = :id")
    Optional<Internship> findByIdForUpdate(@Param("id") Long id);

    /** Stages d'un stagiaire, le plus récent d'abord. */
    List<Internship> findByInternIdOrderByStartDateDescIdDesc(Long internId);

    /** Self-Service encadrant : tous ses stages, le plus récent d'abord. */
    List<Internship> findBySupervisorUserIdOrderByStartDateDescIdDesc(Long supervisorUserId);

    /**
     * Stages non annulés du stagiaire qui chevauchent [from, to] (décision 7).
     * {@code excludeId} n'est jamais null — voir {@link #NO_EXCLUSION}.
     */
    @Query("""
            SELECT s FROM Internship s
            WHERE s.internId = :internId AND s.id <> :excludeId
              AND (s.manualStatus IS NULL OR s.manualStatus <> com.daf360.rh.domain.enums.InternshipManualStatus.CANCELLED)
              AND s.startDate <= :to
              AND COALESCE(s.actualEndDate, s.endDate) >= :from
            ORDER BY s.startDate
            """)
    List<Internship> findOverlapping(@Param("internId") Long internId, @Param("from") LocalDate from,
                                     @Param("to") LocalDate to, @Param("excludeId") Long excludeId);

    /** Pas de stage à exclure du contrôle de chevauchement (création). */
    Long NO_EXCLUSION = -1L;
}
