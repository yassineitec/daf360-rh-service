package com.daf360.rh.dto.recruitment;

import com.daf360.rh.domain.enums.RecruitmentDemandStatus;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * Recherche et panneau Filtres des listes de demandes de recrutement (historique
 * « Recrutement », file « Demande de recrutement »), appliqués par le serveur AVANT la
 * pagination : ils portent sur toutes les demandes, plus seulement sur la page chargée.
 * Tous facultatifs ; absent = pas de filtre.
 */
@Data
public class RecruitmentDemandFilter {
    /** Plusieurs statuts : statuts=APPROUVEE,REJETEE. */
    private List<RecruitmentDemandStatus> statuts;
    /** Décidées seulement : tout sauf EN_ATTENTE (l'historique). */
    private boolean decided;
    /** Intitulé (exact ou générique) ou département. */
    private String search;
    /** Département (libellé français stocké). */
    private String department;
    /** Motif de recrutement (code). */
    private String reason;
    /** Niveau d'urgence (libellé français de la liste URGENCY_LEVEL). */
    private String urgency;
    /** none = sans candidat, some = au moins un. */
    private String candidates;
    /**
     * Choix multiple du panneau Filtres : department / reason / urgency répétés. Remplis par
     * le contrôleur depuis les paramètres bruts (jamais découpés sur les virgules : certains
     * libellés de département en contiennent) ; fusionnés avec les champs uniques ci-dessus.
     */
    private List<String> departments;
    private List<String> reasons;
    private List<String> urgencies;
    /** Déposées il y a plus de N jours. */
    private Integer olderThanDays;
    /** Dépôt : début inclus, fin exclue (minuit local de l'écran). */
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private OffsetDateTime submittedFrom;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private OffsetDateTime submittedBefore;
}
