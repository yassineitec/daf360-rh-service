package com.daf360.rh.dto.internship;

import com.daf360.rh.domain.enums.InternshipStatus;

import java.time.LocalDate;

public record PlanningItemDto(Long internshipId, String reference, Long internId, String matricule, String internName,
        String typeLabel, String departmentLabel, String supervisorName, LocalDate startDate, LocalDate endDate,
        LocalDate actualEndDate, LocalDate effectiveEndDate, InternshipStatus status, boolean archived) {}
