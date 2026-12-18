package com.daf360.rh.dto.internship;

import com.daf360.rh.domain.enums.InternshipStatus;

import java.time.LocalDate;
import java.util.List;

public record PlanningFilter(LocalDate from, LocalDate to, Long typeId, Long departmentId, Long supervisorId,
                             List<InternshipStatus> status, boolean archived, List<Long> paysId) {}
