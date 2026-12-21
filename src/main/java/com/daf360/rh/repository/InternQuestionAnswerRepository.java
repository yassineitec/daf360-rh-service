package com.daf360.rh.repository;

import com.daf360.rh.domain.InternQuestionAnswer;
import com.daf360.rh.domain.enums.QuestionAudience;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface InternQuestionAnswerRepository extends JpaRepository<InternQuestionAnswer, Long> {
    List<InternQuestionAnswer> findByInternshipIdOrderByAudienceAscSortOrderAscIdAsc(Long internshipId);

    boolean existsByInternshipIdAndAudience(Long internshipId, QuestionAudience audience);

    /** Stages (parmi {@code ids}) qui ont déjà des réponses de ce public — un seul aller-retour. */
    @Query("SELECT DISTINCT a.internshipId FROM InternQuestionAnswer a WHERE a.internshipId IN :ids AND a.audience = :audience")
    List<Long> findInternshipIdsWithAnswers(@Param("ids") java.util.Collection<Long> ids, @Param("audience") QuestionAudience audience);

    /** Réponses rattachées à ces réunions (PV de réunion, questionnaire de clôture) — un seul aller-retour. */
    List<InternQuestionAnswer> findByMeetingIdInOrderBySortOrderAscIdAsc(java.util.Collection<Long> meetingIds);
    @Modifying
    @Query("DELETE FROM InternQuestionAnswer a WHERE a.meetingId = :meetingId AND a.audience = :audience")
    int deleteByMeetingIdAndAudience(@Param("meetingId") Long meetingId, @Param("audience") QuestionAudience audience);
    @Modifying
    @Query("DELETE FROM InternQuestionAnswer a WHERE a.internshipId = :internshipId AND a.audience = :audience")
    int deleteByInternshipIdAndAudience(@Param("internshipId") Long internshipId, @Param("audience") QuestionAudience audience);
}
