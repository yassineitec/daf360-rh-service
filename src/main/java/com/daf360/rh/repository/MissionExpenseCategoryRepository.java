package com.daf360.rh.repository;

import com.daf360.rh.domain.MissionExpenseCategory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface MissionExpenseCategoryRepository extends JpaRepository<MissionExpenseCategory, Long> {

    List<MissionExpenseCategory> findAllByOrderBySortOrderAscIdAsc();

    List<MissionExpenseCategory> findAllByIsActiveTrueOrderBySortOrderAscIdAsc();

    Optional<MissionExpenseCategory> findByCode(String code);
}
