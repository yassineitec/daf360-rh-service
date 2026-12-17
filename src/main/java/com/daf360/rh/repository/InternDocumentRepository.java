package com.daf360.rh.repository;

import com.daf360.rh.domain.InternDocument;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface InternDocumentRepository extends JpaRepository<InternDocument, Long> {
    List<InternDocument> findByInternIdAndDeletedFalseOrderByUploadedAtDesc(Long internId);
}
