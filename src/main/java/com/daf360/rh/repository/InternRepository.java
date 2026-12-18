package com.daf360.rh.repository;

import com.daf360.rh.domain.Intern;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface InternRepository extends JpaRepository<Intern, Long> {

    /** Every write path loads the intern through this: the row stays locked until the commit. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Intern i WHERE i.id = :id")
    Optional<Intern> findByIdForUpdate(@Param("id") Long id);
}
