package com.daf360.rh.dto.internship;

import java.util.List;

/** Filtres de l'écran « Documents et conventions ». {@code q} : nom, prénom, matricule ou nom de fichier. */
public record DocumentFilter(Long typeId, Long internId, Long internshipId, String q, List<Long> paysId) {}
