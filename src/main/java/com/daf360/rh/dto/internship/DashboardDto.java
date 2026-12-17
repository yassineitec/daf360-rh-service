package com.daf360.rh.dto.internship;

import com.daf360.rh.domain.enums.InternshipStatus;

import java.util.List;
import java.util.Map;

public record DashboardDto(long total, Map<InternshipStatus, Long> byStatus, long inProgress, long upcoming, long completed,
        List<CountDto> byDepartment, List<CountDto> byType, List<PlanningItemDto> startingSoon,
        List<PlanningItemDto> endingSoon, int upcomingDays) {}
