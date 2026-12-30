package com.daf360.rh.dto.internship;

import com.daf360.rh.domain.enums.InternshipStatus;

import java.time.LocalDate;
import java.util.List;

/** Type, département et encadrant : une ou plusieurs valeurs (vide ou null = aucun filtre). */
public record PlanningFilter(LocalDate from, LocalDate to, List<Long> typeIds, List<Long> departmentIds, List<Long> supervisorIds,
                             List<InternshipStatus> status, boolean archived, List<Long> paysId) {}
