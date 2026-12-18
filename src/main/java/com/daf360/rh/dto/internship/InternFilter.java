package com.daf360.rh.dto.internship;

import com.daf360.rh.domain.enums.InternshipStatus;

import java.time.LocalDate;
import java.util.List;

/** Filtres de la liste des stagiaires : tous portent sur le stage le plus récent de chaque stagiaire. */
public record InternFilter(String q, Long typeId, Long departmentId, Long supervisorId, List<InternshipStatus> status,
                           LocalDate from, LocalDate to, boolean archived, List<Long> paysId) {}
