package com.daf360.rh.repository;

import com.daf360.rh.domain.InternQuestion;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface InternQuestionRepository extends JpaRepository<InternQuestion, Long> {
    List<InternQuestion> findBySetIdOrderBySortOrderAscIdAsc(Long setId);
    List<InternQuestion> findBySetIdInOrderBySetIdAscSortOrderAscIdAsc(Collection<Long> setIds);

    @Modifying
    @Query("DELETE FROM InternQuestion q WHERE q.setId = :setId")
    int deleteBySetId(@Param("setId") Long setId);
}
