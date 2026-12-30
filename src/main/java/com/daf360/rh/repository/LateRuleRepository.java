package com.daf360.rh.repository;

import com.daf360.rh.domain.LateRule;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface LateRuleRepository extends JpaRepository<LateRule, Long> {

    /** Every rule of these regimes with its levels, newest first. */
    @EntityGraph(attributePaths = "levels")
    List<LateRule> findByRegimeIdInOrderByEffectiveFromDesc(Collection<Long> regimeIds);
}
