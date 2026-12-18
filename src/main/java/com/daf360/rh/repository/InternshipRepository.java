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

    /** Le stagiaire d'un stage, sans charger le stage (les écritures verrouillent le stagiaire d'abord). */
    @Query("SELECT s.internId FROM Internship s WHERE s.id = :id")
    Optional<Long> findInternIdById(@Param("id") Long id);

    /**
     * Stages non annulés du stagiaire qui chevauchent [from, to] (décision 7). Fin d'un stage existant :
     * date effective, sinon jour de clôture pour un stage clôturé, sinon fin prévue — même règle que
     * {@link Internship#blockingEndDate()}. {@code excludeId} n'est jamais null — voir {@link #NO_EXCLUSION}.
     */
    @Query(value = OVERLAP_SQL, nativeQuery = true)
    List<Internship> findOverlapping(@Param("internId") Long internId, @Param("from") LocalDate from,
                                     @Param("to") LocalDate to, @Param("excludeId") Long excludeId);

    String OVERLAP_SQL = """
            SELECT s.* FROM dbo.internships s
            WHERE s.intern_id = :internId AND s.id <> :excludeId
              AND (s.manual_status IS NULL OR s.manual_status <> 'CANCELLED')
              AND s.start_date <= :to
              AND COALESCE(s.actual_end_date,
                           CASE WHEN s.closed = 1 AND s.closed_at IS NOT NULL THEN CAST(s.closed_at AS date) END,
                           s.end_date) >= :from
            ORDER BY s.start_date, s.id
            """;

    /** Pas de stage à exclure du contrôle de chevauchement (création). */
    Long NO_EXCLUSION = -1L;
}
