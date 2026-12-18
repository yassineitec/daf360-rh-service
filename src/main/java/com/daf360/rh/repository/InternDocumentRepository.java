package com.daf360.rh.repository;

import com.daf360.rh.domain.InternDocument;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface InternDocumentRepository extends JpaRepository<InternDocument, Long> {
    List<InternDocument> findByInternIdAndDeletedFalseOrderByUploadedAtDesc(Long internId);

    /** Le stagiaire d'un document, sans charger le document (verrou stagiaire d'abord). */
    @Query("SELECT d.internId FROM InternDocument d WHERE d.id = :id")
    Optional<Long> findInternIdById(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM InternDocument d WHERE d.id = :id")
    Optional<InternDocument> findByIdForUpdate(@Param("id") Long id);
}
