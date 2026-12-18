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

    @Modifying
    @Query("DELETE FROM InternQuestionAnswer a WHERE a.internshipId = :internshipId AND a.audience = :audience")
    int deleteByInternshipIdAndAudience(@Param("internshipId") Long internshipId, @Param("audience") QuestionAudience audience);
}
