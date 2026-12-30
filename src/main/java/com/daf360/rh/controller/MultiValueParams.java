package com.daf360.rh.controller;

import com.daf360.rh.domain.enums.DemandeEtat;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Filtres à choix multiple des listes d'absences (congés, autorisations, télétravail —
 * 2026-12-29) : paramètres RÉPÉTÉS ({@code etat=VALIDE&etat=REFUSE}), une seule valeur pour
 * les anciens appelants.
 *
 * <p>Lus à la main : un {@code List<String>} de Spring découperait aussi sur les virgules,
 * et un paramètre simple (String) les joindrait par des virgules.
 */
final class MultiValueParams {

    private MultiValueParams() {}

    /** Les valeurs non vides du paramètre, dans l'ordre reçu ; vide = aucun filtre. */
    static List<String> multi(HttpServletRequest request, String name) {
        String[] values = request.getParameterValues(name);
        if (values == null) return List.of();
        return Arrays.stream(values)
                .filter(v -> v != null && !v.isBlank())
                .map(String::trim)
                .toList();
    }

    /**
     * Les états cochés ({@code etat} répété). Une valeur inconnue répond 400, comme l'ancien
     * {@code @RequestParam DemandeEtat etat}.
     */
    static List<DemandeEtat> etats(HttpServletRequest request) {
        List<DemandeEtat> out = new ArrayList<>();
        for (String v : multi(request, "etat")) {
            try {
                out.add(DemandeEtat.valueOf(v));
            } catch (IllegalArgumentException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "etat invalide : " + v);
            }
        }
        return out;
    }
}
