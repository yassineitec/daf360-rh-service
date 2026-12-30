package com.daf360.rh.dto.recruitment;

import java.util.List;

/**
 * Cartes KPI et options des filtres d'une liste de demandes de recrutement, calculées sur
 * TOUTES les demandes filtrées (pas la page chargée).
 *
 * @param total        nombre de demandes
 * @param headcount    postes demandés (somme des effectifs)
 * @param noCandidates demandes sans candidat
 * @param older        demandes déposées il y a plus de {@code olderThanDays} jours (7 par défaut)
 * @param departments  départements présents (libellé FR, libellé EN éventuel)
 * @param urgencies    niveaux d'urgence présents (libellé FR)
 */
public record RecruitmentDemandListSummary(
        long total,
        long headcount,
        long noCandidates,
        long older,
        List<Department> departments,
        List<String> urgencies) {

    public record Department(String labelFr, String labelEn) {}
}
