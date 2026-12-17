package com.daf360.rh.repository;

import com.daf360.rh.domain.InternshipHistory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface InternshipHistoryRepository extends JpaRepository<InternshipHistory, Long> {
    List<InternshipHistory> findByInternIdOrderByCreatedAtDescIdDesc(Long internId);
}
