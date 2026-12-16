package com.daf360.rh.domain.enums;

/**
 * Statut de la MISSION (spécification §8.2, V155). Les frais ont leur propre statut :
 * {@link MissionExpenseStatus}. Correspond à CK_Mission_Status dans DAF360_HR.missions.
 */
public enum MissionStatus {
    /** Créée ou reportée, en attente de décision RH. */
    PENDING_VALIDATION,
    /** Approuvée par le RH : frais saisissables, collaborateur notifié. */
    VALIDATED,
    /** Rejetée (motif obligatoire) : aucun frais possible. */
    REFUSED,
    /** Validée et date de retour passée — posé par MissionCompletionJob. */
    COMPLETED;

    /** Une mission qui peut recevoir des frais (RG01). */
    public boolean acceptsExpenses() { return this == VALIDATED || this == COMPLETED; }
}
