package com.daf360.rh.lifecycle;

import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Defines allowed state transitions per contract type.
 * D3-96: each contract type has its own state machine.
 * Used by EmployeeLifecycleService.transitionState() to validate requested transitions.
 *
 * <p>Aligned on the spec « Cycle de vie fonctionnel d'un employé » (2026-11-30):
 * <ul>
 *   <li>CDI / CDD / CIVP — Recrutement → Période d'essai at signature (or straight to
 *       Actif when the contract has no trial). A renewed CDD stays renewable (up to the
 *       country's maximum) and convertible to CDI. A conversion closes the old contract.</li>
 *   <li>Stage — Candidature (RECRUTEMENT) → Convention signée → Stage actif → Fin.</li>
 *   <li>Freelance — Sourcing → Contrat de prestation → Mission active (prolongée) → Fin de
 *       mission → nouvelle mission ; résiliation.</li>
 *   <li>Détachement — Accord de détachement → Détachement actif (renouvelé) → Retour
 *       entité A / Intégration définitive (entité B) / Rupture de l'accord.</li>
 * </ul>
 */
@Component
public class LifecycleStateMachine {

    public List<String> getAllowedTransitions(String contractType, String currentStatus) {
        return switch (contractType) {

            case "CDI" -> switch (currentStatus) {
                // ACTIF directly: a CDI signed without a trial period (noTrialPeriod).
                case "RECRUTEMENT"   -> List.of("PERIODE_ESSAI", "ACTIF");
                case "PERIODE_ESSAI" -> List.of("ACTIF", "RUPTURE_PE");
                case "ACTIF"         -> List.of("ACTIF", "SUSPENDU", "FIN_CONTRAT", "RETRAITE");
                case "SUSPENDU"      -> List.of("ACTIF", "FIN_CONTRAT");
                case "FIN_CONTRAT"   -> List.of("INACTIF");
                case "RETRAITE"      -> List.of("INACTIF");
                case "RUPTURE_PE"    -> List.of("INACTIF");
                default              -> List.of();
            };

            case "CDD" -> switch (currentStatus) {
                case "RECRUTEMENT"        -> List.of("PERIODE_ESSAI", "ACTIF");
                case "PERIODE_ESSAI"      -> List.of("ACTIF", "RUPTURE_PE");
                case "ACTIF"              -> List.of("RENOUVELLEMENT_CDD", "CONVERSION_CDI", "FIN_CONTRAT");
                // A renewed CDD is still a running CDD: renewed again (within the maximum),
                // converted to CDI, or ended.
                case "RENOUVELLEMENT_CDD" -> List.of("RENOUVELLEMENT_CDD", "ACTIF", "CONVERSION_CDI", "FIN_CONTRAT");
                case "CONVERSION_CDI"     -> List.of("INACTIF");
                case "FIN_CONTRAT"        -> List.of("INACTIF");
                case "RUPTURE_PE"         -> List.of("INACTIF");
                default                   -> List.of();
            };

            case "CIVP" -> switch (currentStatus) {
                case "RECRUTEMENT"    -> List.of("PERIODE_ESSAI", "ACTIF");
                case "PERIODE_ESSAI"  -> List.of("ACTIF", "RUPTURE_PE");
                case "ACTIF"          -> List.of("CONVERSION_CDI", "FIN_CONTRAT");
                case "CONVERSION_CDI" -> List.of("INACTIF");
                case "FIN_CONTRAT"    -> List.of("INACTIF");
                case "RUPTURE_PE"     -> List.of("INACTIF");
                default               -> List.of();
            };

            case "STAGE" -> switch (currentStatus) {
                // RECRUTEMENT = « Candidature stagiaire » until the convention is signed.
                case "RECRUTEMENT"       -> List.of("CONVENTION_SIGNEE");
                case "CONVENTION_SIGNEE" -> List.of("STAGE_ACTIF");
                case "STAGE_ACTIF"       -> List.of("FIN_STAGE", "FIN_CONTRAT");
                case "FIN_STAGE"         -> List.of("INACTIF");
                case "FIN_CONTRAT"       -> List.of("INACTIF");
                default                  -> List.of();
            };

            case "FREELANCE" -> switch (currentStatus) {
                case "SOURCING_PRESTATAIRE" -> List.of("CONTRAT_PRESTATION");
                case "CONTRAT_PRESTATION"   -> List.of("MISSION_ACTIVE", "RESILIATION");
                case "MISSION_ACTIVE"       -> List.of("MISSION_ACTIVE", "FIN_MISSION", "RESILIATION");
                case "FIN_MISSION"          -> List.of("MISSION_ACTIVE", "INACTIF");
                case "RESILIATION"          -> List.of("INACTIF");
                default                     -> List.of();
            };

            case "DETACHEMENT" -> switch (currentStatus) {
                // RECRUTEMENT / ACTIF: rows created before V169 (they started in RECRUTEMENT,
                // which this machine never knew). They join the process at the agreement.
                case "RECRUTEMENT", "ACTIF"   -> List.of("ACCORD_DETACHEMENT");
                case "ACCORD_DETACHEMENT"     -> List.of("DETACHEMENT_ACTIF", "RUPTURE_ACCORD");
                case "DETACHEMENT_ACTIF"      -> List.of("DETACHEMENT_ACTIF", "RETOUR_ENTITE_A",
                                                          "INTEGRATION_DEFINITIVE", "RUPTURE_ACCORD");
                case "RETOUR_ENTITE_A"        -> List.of("INACTIF");
                case "INTEGRATION_DEFINITIVE" -> List.of("INACTIF");
                case "RUPTURE_ACCORD"         -> List.of("INACTIF");
                default                       -> List.of();
            };

            default -> List.of();
        };
    }

    public boolean isTransitionAllowed(String contractType, String fromStatus, String toStatus) {
        return getAllowedTransitions(contractType, fromStatus).contains(toStatus);
    }

    /**
     * Statuses of a contract that is running — where a deadline can be decided
     * (« Décider ») and where the end-of-contract alert makes sense.
     */
    public static final List<String> RUNNING_STATUSES = List.of(
        "ACTIF", "SUSPENDU", "RENOUVELLEMENT_CDD", "STAGE_ACTIF", "MISSION_ACTIVE", "DETACHEMENT_ACTIF");
}
