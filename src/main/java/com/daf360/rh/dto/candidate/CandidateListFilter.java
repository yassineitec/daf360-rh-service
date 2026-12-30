package com.daf360.rh.dto.candidate;

import java.time.LocalDate;
import java.util.List;

/**
 * Optional filters of the recruitment list ({@code GET /api/hr/candidates}), on top of
 * status / stage / search. Every field is optional (liste vide = pas de filtre).
 * Départements et demandes sont multi-sélection : un candidat passe s'il appartient à l'un
 * d'eux. {@code spontaneous} ajoute à la sélection des demandes les candidatures qui ne
 * répondent à aucune demande (seul, il ne garde qu'elles).
 * {@code createdFrom} / {@code createdTo} are both inclusive calendar days, read in the
 * entity's timezone.
 */
public record CandidateListFilter(
        List<Long> departmentIds,
        List<Long> demandIds,
        boolean spontaneous,
        LocalDate createdFrom,
        LocalDate createdTo) {

    public CandidateListFilter {
        departmentIds = departmentIds == null ? List.of() : List.copyOf(departmentIds);
        demandIds     = demandIds == null ? List.of() : List.copyOf(demandIds);
    }
}
