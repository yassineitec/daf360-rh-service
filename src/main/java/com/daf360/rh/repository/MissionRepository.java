package com.daf360.rh.repository;

import com.daf360.rh.domain.Mission;
import com.daf360.rh.domain.enums.MissionExpenseStatus;
import com.daf360.rh.domain.enums.MissionStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface MissionRepository extends JpaRepository<Mission, Long> {

    /**
     * Every write path loads the mission through this: the row stays locked until the end of the
     * transaction, so two concurrent decisions (validate vs refuse, submit vs edit…) are serialised.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM Mission m WHERE m.id = :id")
    Optional<Mission> findByIdForUpdate(@Param("id") Long id);

    /** Missions personnelles (§2.2) : celles que l'appelant a créées, tous statuts. */
    List<Mission> findByCreatedByOrderByStartDateDesc(Long createdBy);

    /** « Gestion des missions » avec RH_VIEW_ALL_MISSIONS : toutes les missions de ces pays. */
    List<Mission> findByPaysIdInOrderByStartDateDesc(Collection<Long> paysIds);

    /** Même chose, périmètre non filtré (« Tous les pays »). */
    List<Mission> findAllByOrderByStartDateDesc();

    /**
     * Qui est en mission un jour donné, pour TOUT un ensemble d'employés — la question que
     * pose {@code PresenceStatusJob} une fois par entité et par matin. En lot, pas une requête
     * par personne. Les statuts sont un paramètre : la tâche dit explicitement lesquels comptent.
     */
    @Query("""
            SELECT m FROM Mission m
            WHERE m.employeeUserId IN :userIds
              AND m.status IN :statuses
              AND m.startDate <= :day
              AND m.endDate   >= :day
            """)
    List<Mission> findCovering(@Param("userIds") Collection<Long> userIds,
                               @Param("statuses") Collection<MissionStatus> statuses,
                               @Param("day") LocalDate day);

    /**
     * Missions qui occupent le collaborateur : en attente, validées ou terminées (une refusée
     * ne bloque rien). {@code excludeId} n'est jamais null — voir {@link #NO_EXCLUSION}.
     */
    @Query("""
            SELECT m FROM Mission m
            WHERE m.employeeUserId = :userId
              AND m.id <> :excludeId
              AND m.status IN (com.daf360.rh.domain.enums.MissionStatus.PENDING_VALIDATION,
                               com.daf360.rh.domain.enums.MissionStatus.VALIDATED,
                               com.daf360.rh.domain.enums.MissionStatus.COMPLETED)
              AND m.startDate <= :to
              AND m.endDate   >= :from
            """)
    List<Mission> findOverlapping(@Param("userId") Long userId,
                                  @Param("from") LocalDate from,
                                  @Param("to") LocalDate to,
                                  @Param("excludeId") Long excludeId);

    /** Self-Service : missions validées ou terminées du collaborateur (§7). */
    @Query("""
            SELECT m FROM Mission m
            WHERE m.employeeUserId = :userId
              AND m.status IN (com.daf360.rh.domain.enums.MissionStatus.VALIDATED,
                               com.daf360.rh.domain.enums.MissionStatus.COMPLETED)
            ORDER BY m.startDate DESC
            """)
    List<Mission> findVisibleToEmployee(@Param("userId") Long userId);

    /**
     * Calendrier du collaborateur : validées / terminées qui CHEVAUCHENT [from, to] — une
     * mission à cheval sur deux mois apparaît dans les deux.
     */
    @Query("""
            SELECT m FROM Mission m
            WHERE m.employeeUserId = :userId
              AND m.status IN (com.daf360.rh.domain.enums.MissionStatus.VALIDATED,
                               com.daf360.rh.domain.enums.MissionStatus.COMPLETED)
              AND m.startDate <= :to
              AND m.endDate   >= :from
            ORDER BY m.startDate
            """)
    List<Mission> findEmployeeCalendar(@Param("userId") Long userId,
                                       @Param("from") LocalDate from,
                                       @Param("to") LocalDate to);

    /** Job de clôture (RG13). */
    List<Mission> findByStatusAndEndDateBefore(MissionStatus status, LocalDate day);

    /** File finance (RG03). */
    List<Mission> findByExpenseStatusOrderByStartDateAsc(MissionExpenseStatus status);

    List<Mission> findByExpenseStatusAndPaysIdInOrderByStartDateAsc(MissionExpenseStatus status,
                                                                   Collection<Long> paysIds);

    /** « Frais des missions » : missions qui acceptent des frais. */
    List<Mission> findByStatusInOrderByStartDateDesc(Collection<MissionStatus> statuses);

    List<Mission> findByStatusInAndPaysIdInOrderByStartDateDesc(Collection<MissionStatus> statuses,
                                                               Collection<Long> paysIds);

    /** Sentinel for {@link #findOverlapping} when no mission is being edited. */
    Long NO_EXCLUSION = -1L;
}
