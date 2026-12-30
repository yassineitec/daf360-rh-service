package com.daf360.rh.dto.requests;

import com.daf360.rh.domain.enums.RequestStatus;
import lombok.Data;

@Data
public class RequestFilterDto {
    private Long          profileId;
    /** Un ou plusieurs pays (drapeaux de la navbar) ; vide = tout le périmètre du rôle. */
    private java.util.List<Long> paysIds;
    private RequestStatus status;
    private Long          typeId;
    /** Plusieurs types (panneau Filtres, choix multiple) ; fusionnés avec {@code typeId} ; vide = tous. */
    private java.util.List<Long> typeIds;
    /** Undecided requests only (the /rh/requests inbox); ignored when a status is given. */
    private boolean       open;

    // ── Panneau Filtres et recherche des écrans RH, appliqués AVANT la pagination ──────────

    /** Décidées seulement (APPROVED / REJECTED / CANCELLED) — l'historique /rh/requests-history. */
    private boolean       decided;
    /** Sélection de statuts (s'ajoute à {@code status}) ; vide = tous. */
    private java.util.List<RequestStatus> statuses;
    /** Nom du collaborateur (contient, sans casse). */
    private String        search;
    /** Urgence SLA d'une demande en cours : critical (échue) / warning (≤ 72 h) / ok. */
    private String        urgency;
    /** Bornes de la date de dépôt : début inclus, fin EXCLUE (minuit local du lendemain). */
    private java.time.OffsetDateTime submittedFrom;
    private java.time.OffsetDateTime submittedBefore;
    /** Bornes de la date de décision (date de résolution, sinon dernière mise à jour). */
    private java.time.OffsetDateTime decidedFrom;
    private java.time.OffsetDateTime decidedBefore;
}
