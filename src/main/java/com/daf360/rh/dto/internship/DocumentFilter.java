package com.daf360.rh.dto.internship;

import java.util.List;

/**
 * Filtres de l'écran « Documents et conventions ». {@code q} : nom, prénom, matricule ou nom de fichier.
 * Type, stagiaire et stage : une ou plusieurs valeurs (vide ou null = aucun filtre).
 */
public record DocumentFilter(List<Long> typeIds, List<Long> internIds, List<Long> internshipIds, String q, List<Long> paysId) {}
