package com.daf360.rh.repository;

import com.daf360.rh.domain.MissionExpenseSubcategory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface MissionExpenseSubcategoryRepository extends JpaRepository<MissionExpenseSubcategory, Long> {

    List<MissionExpenseSubcategory> findAllByOrderByCategoryIdAscSortOrderAscIdAsc();

    List<MissionExpenseSubcategory> findByCategoryIdOrderBySortOrderAscIdAsc(Long categoryId);
}
