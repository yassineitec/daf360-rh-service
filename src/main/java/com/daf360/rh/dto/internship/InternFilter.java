package com.daf360.rh.dto.internship;

import com.daf360.rh.domain.enums.InternshipStatus;

import java.time.LocalDate;
import java.util.List;

/**
 * Filtres de la liste des stagiaires : tous portent sur le stage le plus récent de chaque stagiaire.
 * Type, département et encadrant : une ou plusieurs valeurs (vide ou null = aucun filtre).
 */
public record InternFilter(String q, List<Long> typeIds, List<Long> departmentIds, List<Long> supervisorIds,
                           List<InternshipStatus> status, LocalDate from, LocalDate to, boolean archived, List<Long> paysId) {}
