package com.daf360.rh.dto.internship;

import java.time.OffsetDateTime;

public record InternDocumentDto(Long id, Long internId, String internMatricule, String internName,
        Long internshipId, String internshipReference, Long typeId, String typeLabel, String fileName,
        String contentType, long sizeBytes, String uploadedByName, OffsetDateTime uploadedAt) {}
