package com.daf360.rh.dto.internship;

import com.daf360.rh.domain.enums.QuestionAudience;

import java.time.OffsetDateTime;
import java.util.List;

public record QuestionSetDto(Long id, QuestionAudience audience, Long typeId, String typeLabel, Long departmentId,
        String departmentLabel, String label, boolean active, List<QuestionDto> questions, String updatedByName,
        OffsetDateTime updatedAt) {}
