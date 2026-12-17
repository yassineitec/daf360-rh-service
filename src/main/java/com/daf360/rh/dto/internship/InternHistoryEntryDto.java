package com.daf360.rh.dto.internship;

import com.daf360.rh.domain.enums.InternshipEvent;

import java.time.OffsetDateTime;

public record InternHistoryEntryDto(Long id, Long internshipId, String internshipReference, InternshipEvent event,
        String details, Long actorUserId, String actorName, OffsetDateTime createdAt) {}
