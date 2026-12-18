package com.daf360.rh.repository;

import com.daf360.rh.domain.InternQuestionSet;
import com.daf360.rh.domain.enums.QuestionAudience;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface InternQuestionSetRepository extends JpaRepository<InternQuestionSet, Long> {
    List<InternQuestionSet> findByAudienceAndActiveTrue(QuestionAudience audience);
    List<InternQuestionSet> findAllByOrderByAudienceAscLabelAscIdAsc();
}
